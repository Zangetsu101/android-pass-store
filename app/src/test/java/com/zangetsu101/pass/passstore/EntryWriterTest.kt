// SPDX-License-Identifier: GPL-3.0-or-later
package com.zangetsu101.pass.passstore

import com.zangetsu101.pass.decryption.EditableEntry
import com.zangetsu101.pass.decryption.EntryEditSource
import com.zangetsu101.pass.decryption.ciphertextDigest
import com.zangetsu101.pass.otp.Otp
import com.zangetsu101.pass.testing.TestPassStore
import com.zangetsu101.pass.testing.testPassStore
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import java.io.File
import java.io.IOException

@OptIn(ExperimentalCoroutinesApi::class)
class EntryWriterTest {
    @TempDir lateinit var tempDir: File

    private lateinit var store: TestPassStore
    private val pushFailures = mutableListOf<Unit>()

    private fun writerTest(body: suspend TestScope.() -> Unit) =
        runTest {
            store = testPassStore(tempDir)
            backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { store.writer.pushFailures.collect { pushFailures += it } }
            body()
        }

    @Test
    fun `a failed push after a save reports a failure and keeps the saved entry`() =
        writerTest {
            val entry = store.write(ALICE, "old\nlogin: alice\n")
            val source = EntryEditSource(EditableEntry("old\nlogin: alice\n"), entry.encryptedFile.readBytes().ciphertextDigest())
            store.git.pushAnswer = { throw IOException("read-only remote") }

            store.writer.save(entry, source, "new", "login: alice", PasswordSource.Given)
            advanceUntilIdle()

            assertEquals(1, pushFailures.size)
            assertEquals("new\nlogin: alice\n", store.read(ALICE))
        }

    @Test
    fun `a failed push after an insert or a delete is not reported`() =
        writerTest {
            val alice = store.write(ALICE, "old\n")
            var pushes = 0
            store.git.pushAnswer = {
                pushes++
                throw IOException("read-only remote")
            }

            store.writer.insert(EntryPath("web/gitlab.com/bob"), null, "new", "", PasswordSource.Given)
            store.writer.delete(alice, alice.encryptedFile.readBytes().ciphertextDigest())
            advanceUntilIdle()

            assertEquals(2, pushes)
            assertEquals(emptyList<Unit>(), pushFailures)
            assertEquals("new\n", store.read("web/gitlab.com/bob.gpg"))
            assertFalse(store.exists(ALICE))
        }

    @ParameterizedTest
    @ValueSource(strings = ["", "   ", "two words", "tab\tinside"])
    fun `an insert of an empty password or a password with a space is rejected`(secret: String) =
        writerTest {
            val failure = runCatching { store.writer.insert(EntryPath("web/gitlab.com/bob"), null, secret, "", PasswordSource.Given) }

            assertEquals("enter a password", failure.exceptionOrNull()?.message)
            assertFalse(store.exists("web/gitlab.com/bob.gpg"))
        }

    @Test
    fun `a delete with the digest of an older version keeps the entry`() =
        writerTest {
            val alice = store.write(ALICE, "old\n")

            val failure = runCatching { store.writer.delete(alice, "older".toByteArray().ciphertextDigest()) }

            assertEquals("entry changed on disk · reopen it to delete", failure.exceptionOrNull()?.message)
            assertEquals("old\n", store.read(ALICE))
        }

    @Test
    fun `the insert path check finds a free path, an existing entry and a case clash in the store`() =
        writerTest {
            store.write(ALICE, "old\n")

            val free = store.writer.checkInsertPath(EntryPath("web/github.com/bob"))
            val existing = store.writer.checkInsertPath(EntryPath("web/github.com/alice"))
            val caseClash = store.writer.checkInsertPath(EntryPath("web/GitHub.com/bob"))

            assertEquals(InsertPathCheck.Available, free)
            assertArrayEquals(
                File(store.root, ALICE).readBytes().ciphertextDigest(),
                assertInstanceOf(InsertPathCheck.Existing::class.java, existing).digest,
            )
            assertEquals(
                "\"GitHub.com\" conflicts with \"github.com\" on windows",
                assertInstanceOf(InsertPathCheck.Unavailable::class.java, caseClash).message,
            )
        }

    @Test
    fun `an added otp line keeps the entry, uses the pass-otp message and reports a failed push`() =
        writerTest {
            val (saved, message) = addOtpTo("pw\nusername: alice\n")

            assertEquals("Append OTP secret for web/github.com/alice.", message)
            assertEquals("pw\nusername: alice\n$URI\n", store.read(ALICE))
            assertEquals("GitLab · alice", (saved.entry.credentials.otp as Otp.Totp).label.name)
            assertEquals(1, pushFailures.size)
        }

    @Test
    fun `an otp line that replaces an old one uses the replace message`() =
        writerTest {
            val (_, message) = addOtpTo("pw\notpauth://totp/old?secret=MY\n")

            assertEquals("Replace OTP secret for web/github.com/alice.", message)
            assertEquals("pw\n$URI\n", store.read(ALICE))
        }

    @Test
    fun `an otp line for an entry that changed on disk is not saved`() =
        writerTest {
            val entry = store.write(ALICE, "pw\n")
            val source = EntryEditSource(EditableEntry("pw\n"), entry.encryptedFile.readBytes().ciphertextDigest())
            store.write(ALICE, "new pw\n")

            val failure = runCatching { store.writer.addOtp(entry, source, URI) }

            assertEquals("entry changed on disk · decrypt it again", failure.exceptionOrNull()?.message)
            assertEquals("new pw\n", store.read(ALICE))
            assertEquals(emptyList<String>(), store.git.messages)
        }

    @Test
    fun `an OTP-only Entry holds only the otp line and reports a failed push`() =
        writerTest {
            store.git.pushAnswer = { throw IOException("read-only remote") }

            val saved = store.writer.insertOtp(EntryPath("otp/gitlab/alice"), URI)
            advanceUntilIdle()

            assertEquals(listOf("Add OTP secret for otp/gitlab/alice to store."), store.git.messages)
            assertEquals("$URI\n", store.read("otp/gitlab/alice.gpg"))
            assertEquals(
                listOf("otp/gitlab/alice.gpg"),
                store.passStore.index.value
                    .map { it.path },
            )
            assertEquals("alice", saved.entry.credentials.username)
            assertEquals("GitLab · alice", (saved.entry.credentials.otp as Otp.Totp).label.name)
            assertEquals(1, pushFailures.size)
        }

    @Test
    fun `an OTP-only Entry needs a valid path`() =
        writerTest {
            val failure = runCatching { store.writer.insertOtp(EntryPath("otp//alice"), URI) }

            assertEquals("path has an empty segment", failure.exceptionOrNull()?.message)
            assertEquals(emptyList<String>(), store.git.messages)
        }

    @Test
    fun `an OTP-only Entry cannot overwrite a file that appeared on disk`() =
        writerTest {
            store.write("otp/gitlab/alice.gpg", "pw\n")

            val failure = runCatching { store.writer.insertOtp(EntryPath("otp/gitlab/alice"), URI) }

            assertEquals("entry changed on disk · check the path and try again", failure.exceptionOrNull()?.message)
            assertEquals("pw\n", store.read("otp/gitlab/alice.gpg"))
            assertEquals(emptyList<String>(), store.git.messages)
        }

    private suspend fun TestScope.addOtpTo(plaintext: String): Pair<SavedEntry, String> {
        val entry = store.write(ALICE, plaintext)
        store.git.pushAnswer = { throw IOException("read-only remote") }

        val saved =
            store.writer.addOtp(
                entry,
                EntryEditSource(EditableEntry(plaintext), entry.encryptedFile.readBytes().ciphertextDigest()),
                URI,
            )
        advanceUntilIdle()
        return saved to store.git.messages.single()
    }

    private companion object {
        const val ALICE = "web/github.com/alice.gpg"
        const val URI = "otpauth://totp/GitLab:alice?secret=JBSWY3DPEHPK3PXP&issuer=GitLab"
    }
}
