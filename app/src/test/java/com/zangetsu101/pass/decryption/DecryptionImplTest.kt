// SPDX-License-Identifier: GPL-3.0-or-later
package com.zangetsu101.pass.decryption

import androidx.fragment.app.FragmentActivity
import com.zangetsu101.pass.keymanagement.gpg.GpgKeyProviderImpl
import com.zangetsu101.pass.keymanagement.gpg.GpgKeyStoreImpl
import com.zangetsu101.pass.keymanagement.session.PassphraseProvider
import com.zangetsu101.pass.passstore.EntryEncryption
import com.zangetsu101.pass.passstore.PassEntry
import com.zangetsu101.pass.testing.GPG_PASSPHRASE
import com.zangetsu101.pass.testing.InMemoryCryptoStore
import com.zangetsu101.pass.testing.armoredKey
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import org.bouncycastle.openpgp.api.OpenPGPKey
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.pgpainless.PGPainless
import org.pgpainless.encryption_signing.EncryptionOptions
import org.pgpainless.encryption_signing.ProducerOptions
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.MessageDigest

class DecryptionImplTest {
    @TempDir lateinit var root: File

    private val keyStore = GpgKeyStoreImpl(InMemoryCryptoStore()).apply { storeImportedGpgKey(armoredKey()) }
    private val passphrasePrompt =
        object : PassphraseProvider {
            override suspend fun getPassphrase(activity: FragmentActivity) = GPG_PASSPHRASE
        }
    private val decryption = DecryptionImpl(GpgKeyProviderImpl(passphrasePrompt, keyStore))
    private val activity = mockk<FragmentActivity>()

    @Test
    fun `decrypt keeps the original text and the digest of the ciphertext`() =
        runTest {
            val plaintext = "password\r\nnotes  \r\notpauth://invalid\r\n"
            val entry = entry("alice.gpg", encrypt("alice.gpg", plaintext))
            val digest = MessageDigest.getInstance("SHA-256").digest(entry.encryptedFile.readBytes())

            val decrypted = decryption.decrypt(entry, activity)

            assertEquals("notes  ", decrypted.text.notes)
            assertEquals(plaintext, decrypted.text.login.edit(decrypted.text.login.password, decrypted.text.notes))
            assertArrayEquals(digest, decrypted.ciphertextDigest)
            assertEquals("DecryptedEntry(alice.gpg)", decrypted.toString())
        }

    @Test
    fun `decrypt reads the password, the notes and the Username Line`() =
        runTest {
            val entry = entry("github.com.gpg", encrypt("github.com.gpg", "password123\nurl: https://github.com\nlogin: dave\n"))

            val decrypted = decryption.decrypt(entry, activity)

            assertEquals("password123", decrypted.text.login.password)
            assertEquals("url: https://github.com\nlogin: dave", decrypted.text.notes)
            assertEquals("dave", decrypted.username)
        }

    @Test
    fun `an entry for a different key fails with a message about the imported keyring`() =
        runTest {
            val otherKey = PGPainless.getInstance().generateKey().modernKeyRing("Bob <bob@example.com>")
            val entry =
                entry("alice.gpg", encryptTo(otherKey))

            val failure = runCatching { decryption.decrypt(entry, activity) }.exceptionOrNull()

            assertEquals(
                DecryptionError::class to
                    "couldn't decrypt this entry with the imported keyring. it was likely encrypted to a different key — " +
                    "import the key this store was encrypted to, or re-encrypt the store to your key.",
                failure?.let { it::class to it.message },
            )
        }

    @Test
    fun `a file that is not encrypted fails`() =
        runTest {
            val entry = entry("alice.gpg", "not valid gpg content".toByteArray())

            val failure = runCatching { decryption.decrypt(entry, activity) }.exceptionOrNull()

            assertEquals(DecryptionError::class to "content is not pgp-encrypted", failure?.let { it::class to it.message })
        }

    @Test
    fun `an entry file that cannot be read fails`() =
        runTest {
            val entry = PassEntry("alice.gpg", null, "alice", File(root, "alice.gpg"))

            val failure = runCatching { decryption.decrypt(entry, activity) }.exceptionOrNull()

            assertEquals(DecryptionError::class to "couldn't read this entry.", failure?.let { it::class to it.message })
        }

    private fun encrypt(
        path: String,
        plaintext: String,
    ): ByteArray {
        File(root, ".gpg-id").writeText("alice@example.com\n")
        return EntryEncryption(keyStore.publicKeySource()).encrypt(root, path, plaintext)
    }

    private fun encryptTo(key: OpenPGPKey): ByteArray {
        val output = ByteArrayOutputStream()
        PGPainless
            .getInstance()
            .generateMessage()
            .onOutputStream(output)
            .withOptions(ProducerOptions.encrypt(EncryptionOptions.encryptCommunications().addRecipient(key)))
            .use { it.write("secret".toByteArray()) }
        return output.toByteArray()
    }

    private fun entry(
        path: String,
        ciphertext: ByteArray,
    ): PassEntry {
        val file = File(root, path).apply { writeBytes(ciphertext) }
        return PassEntry(path, null, path.removeSuffix(".gpg"), file)
    }
}
