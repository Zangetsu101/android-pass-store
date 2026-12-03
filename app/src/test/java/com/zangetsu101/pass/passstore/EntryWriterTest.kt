// SPDX-License-Identifier: GPL-3.0-or-later
package com.zangetsu101.pass.passstore

import com.zangetsu101.pass.decryption.EditableEntry
import com.zangetsu101.pass.decryption.EntryEditSource
import com.zangetsu101.pass.decryption.ciphertextDigest
import com.zangetsu101.pass.gitsync.EncryptedEdit
import com.zangetsu101.pass.gitsync.FileCommitInfo
import com.zangetsu101.pass.gitsync.GitSync
import com.zangetsu101.pass.keymanagement.gpg.GpgKeyStore
import com.zangetsu101.pass.keymanagement.gpg.PublicKeySource
import com.zangetsu101.pass.otp.Otp
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import org.bouncycastle.openpgp.PGPPublicKeyRing
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.pgpainless.PGPainless
import java.io.File
import java.time.Instant

class EntryWriterTest {
    @TempDir lateinit var root: File

    @Test
    fun `a push failure reports that the committed edit is still saved`() =
        runTest {
            val ring =
                PGPainless
                    .getInstance()
                    .generateKey()
                    .modernKeyRing("Alice Example <alice@example.com>")
                    .pgpSecretKeyRing
            val key =
                PublicKeySource(
                    PGPPublicKeyRing(ring.publicKeys.asSequence().toList()),
                    ring.map { it.publicKey.keyID }.toSet(),
                )
            val keyStore = mockk<GpgKeyStore>()
            every { keyStore.publicKeySource() } returns key
            File(root, ".gpg-id").writeText("alice@example.com")
            val git = mockk<GitSync>()
            val store = mockk<PassStore>()
            val entry = PassEntry("alice.gpg", null, "alice", File(root, "alice.gpg"))
            val original = byteArrayOf(1)
            val source = EntryEditSource(EditableEntry("old password"), original.ciphertextDigest())
            val commit = FileCommitInfo("abc1234", Instant.EPOCH)
            coEvery { git.commitEdit(entry.path, "Edit password for alice using editor.", any()) } coAnswers {
                thirdArg<(File, ByteArray) -> EncryptedEdit>().invoke(root, original)
                commit
            }
            coEvery { git.push() } throws IllegalStateException("read-only remote")
            coEvery { store.buildIndex() } returns listOf(entry)
            val writer = EntryWriter(git, store, keyStore, backgroundScope)

            val saved = writer.save(entry, source, "newpassword", "", PasswordSource.Given)
            withTimeout(1_000) { writer.pushFailures.first() }

            assertEquals(commit, saved.commit)
            assertEquals(
                "newpassword",
                saved.entry.credentials.secret
                    .concatToString(),
            )
        }

    @Test
    fun `an insert of a generated password uses the pass generate commit message`() =
        runTest {
            val git = mockk<GitSync>()
            val store = mockk<PassStore>()
            coEvery { git.commitInsert(any(), any(), any()) } returns FileCommitInfo("abc1234", Instant.EPOCH)
            coEvery { git.push() } returns Unit
            coEvery { store.buildIndex() } returns emptyList()
            val writer = EntryWriter(git, store, mockk(), backgroundScope)

            writer.insert(EntryPath("dev/github"), null, "password", "", PasswordSource.Generated)

            coVerify { git.commitInsert("dev/github.gpg", "Add generated password for dev/github.", any()) }
        }

    @Test
    fun `a draft cannot overwrite an entry changed by a pull`() =
        runTest {
            val git = mockk<GitSync>()
            val entry = PassEntry("alice.gpg", null, "alice", File("repo/alice.gpg"))
            val source = EntryEditSource(EditableEntry("old password"), byteArrayOf(1).ciphertextDigest())
            coEvery { git.commitEdit(entry.path, "Edit password for alice using editor.", any()) } coAnswers {
                thirdArg<(File, ByteArray) -> EncryptedEdit>().invoke(File("repo"), byteArrayOf(2))
                error("The writer should reject the edit before preparing ciphertext")
            }
            val appScope = CoroutineScope(coroutineContext + SupervisorJob())
            try {
                val writer = EntryWriter(git, mockk(), mockk(), appScope)

                val error = runCatching { writer.save(entry, source, "newpassword", "", PasswordSource.Given) }.exceptionOrNull()

                assertEquals("entry changed on disk · reopen it to edit", error?.message)
                coVerify(exactly = 0) { git.push() }
            } finally {
                appScope.cancel()
            }
        }

    private val uri = "otpauth://totp/GitLab:alice?secret=JBSWY3DPEHPK3PXP&issuer=GitLab"

    private fun testKeyStore(): GpgKeyStore {
        val ring =
            PGPainless
                .getInstance()
                .generateKey()
                .modernKeyRing("Alice Example <alice@example.com>")
                .pgpSecretKeyRing
        val key =
            PublicKeySource(
                PGPPublicKeyRing(ring.publicKeys.asSequence().toList()),
                ring.map { it.publicKey.keyID }.toSet(),
            )
        File(root, ".gpg-id").writeText("alice@example.com")
        return mockk<GpgKeyStore>().also { every { it.publicKeySource() } returns key }
    }

    /** Adds [uri] to an entry with [plaintext] and returns the saved entry and the commit message. */
    private suspend fun kotlinx.coroutines.test.TestScope.addOtpTo(plaintext: String): Pair<SavedEntry, String> {
        val git = mockk<GitSync>()
        val store = mockk<PassStore>()
        val entry = PassEntry("dev/gitlab.com/alice.gpg", "gitlab.com", "alice", File(root, "dev/gitlab.com/alice.gpg"))
        val original = byteArrayOf(1)
        val message = slot<String>()
        coEvery { git.commitEdit(entry.path, capture(message), any()) } coAnswers {
            thirdArg<(File, ByteArray) -> EncryptedEdit>().invoke(root, original)
            FileCommitInfo("abc1234", Instant.EPOCH)
        }
        coEvery { git.push() } throws IllegalStateException("read-only remote")
        coEvery { store.buildIndex() } returns listOf(entry)
        val writer = EntryWriter(git, store, testKeyStore(), backgroundScope)

        val saved = writer.addOtp(entry, EntryEditSource(EditableEntry(plaintext), original.ciphertextDigest()), uri)
        withTimeout(1_000) { writer.pushFailures.first() }
        return saved to message.captured
    }

    @Test
    fun `an added otp line keeps the entry, uses the pass-otp message and reports a failed push`() =
        runTest {
            val (saved, message) = addOtpTo("pw\nusername: alice\n")

            assertEquals("Append OTP secret for dev/gitlab.com/alice.", message)
            assertEquals("pw\nusername: alice\n$uri\n", saved.entry.rawEntry?.plaintext)
            assertEquals("GitLab · alice", (saved.entry.credentials.otp as Otp.Totp).label.name)
        }

    @Test
    fun `an otp line that replaces an old one uses the replace message`() =
        runTest {
            val (saved, message) = addOtpTo("pw\notpauth://totp/old?secret=MY\n")

            assertEquals("Replace OTP secret for dev/gitlab.com/alice.", message)
            assertEquals("pw\n$uri\n", saved.entry.rawEntry?.plaintext)
        }

    @Test
    fun `an OTP-only Entry holds only the otp line and reports a failed push`() =
        runTest {
            val git = mockk<GitSync>()
            val store = mockk<PassStore>()
            coEvery { git.commitInsert("otp/gitlab/alice.gpg", "Add OTP secret for otp/gitlab/alice to store.", any()) } coAnswers {
                thirdArg<(File, ByteArray?) -> EncryptedEdit>().invoke(root, null)
                FileCommitInfo("abc1234", Instant.EPOCH)
            }
            coEvery { git.push() } throws IllegalStateException("read-only remote")
            coEvery { store.buildIndex() } returns emptyList()
            val writer = EntryWriter(git, store, testKeyStore(), backgroundScope)

            val saved = writer.insertOtp(EntryPath("otp/gitlab/alice"), uri)
            withTimeout(1_000) { writer.pushFailures.first() }

            assertEquals("$uri\n", saved.entry.rawEntry?.plaintext)
            assertEquals("alice", saved.entry.credentials.username)
            assertEquals("GitLab · alice", (saved.entry.credentials.otp as Otp.Totp).label.name)
        }

    @Test
    fun `an OTP-only Entry cannot overwrite a file that appeared on disk`() =
        runTest {
            val git = mockk<GitSync>()
            coEvery { git.commitInsert(any(), any(), any()) } coAnswers {
                thirdArg<(File, ByteArray?) -> EncryptedEdit>().invoke(root, byteArrayOf(2))
                error("The writer should reject the insert before preparing ciphertext")
            }
            val appScope = CoroutineScope(coroutineContext + SupervisorJob())
            try {
                val writer = EntryWriter(git, mockk(), mockk(), appScope)

                val error = runCatching { writer.insertOtp(EntryPath("otp/gitlab/alice"), uri) }.exceptionOrNull()

                assertEquals("entry changed on disk · check the path and try again", error?.message)
                coVerify(exactly = 0) { git.push() }
            } finally {
                appScope.cancel()
            }
        }
}
