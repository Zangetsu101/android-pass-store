// SPDX-License-Identifier: GPL-3.0-or-later
package com.zangetsu101.pass.testing

import com.zangetsu101.pass.decryption.DecryptedEntry
import com.zangetsu101.pass.decryption.RawEntry
import com.zangetsu101.pass.decryption.ciphertextDigest
import com.zangetsu101.pass.decryption.parseCredentials
import com.zangetsu101.pass.keymanagement.GpgPrivateKey
import com.zangetsu101.pass.keymanagement.gpg.GpgKeyStoreImpl
import com.zangetsu101.pass.passstore.EntryEncryption
import com.zangetsu101.pass.passstore.EntryWriter
import com.zangetsu101.pass.passstore.PassEntry
import com.zangetsu101.pass.passstore.PassStoreImpl
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import org.pgpainless.PGPainless
import org.pgpainless.decryption_verification.ConsumerOptions
import java.io.ByteArrayOutputStream
import java.io.File

/**
 * A pass store in a temp directory, with the real [PassStoreImpl] and [EntryWriter].
 * Entries are encrypted to a PGPainless key that has no passphrase.
 * [git] is a [FakeGitSync] over the same directory.
 */
internal class TestPassStore(
    val root: File,
    scope: CoroutineScope,
    ioDispatcher: CoroutineDispatcher,
) {
    private val keyStore = GpgKeyStoreImpl(InMemoryCryptoStore()).apply { storeImportedGpgKey(PGPainless.asciiArmor(key.pgpSecretKeyRing)) }
    val git = FakeGitSync(root)
    val passStore = PassStoreImpl({ root }, ioDispatcher)
    val writer = EntryWriter({ root }, git, passStore, keyStore, scope, ioDispatcher)

    init {
        root.mkdirs()
        File(root, ".gpg-id").writeText("$EMAIL\n")
    }

    /** Encrypts [plaintext] at [path], as a pull would bring it in, and returns the entry as the index shows it. */
    suspend fun write(
        path: String,
        plaintext: String,
    ): PassEntry {
        git.seed(path, EntryEncryption(keyStore.publicKeySource()).encrypt(root, path, plaintext))
        return checkNotNull(passStore.readEntry(path))
    }

    /** Puts a file at [path] with no ciphertext in it. Git does not track it, and the index does not change. Use it for tests that only list entries. */
    fun addFile(path: String) {
        File(root, path).apply { parentFile?.mkdirs() }.writeText("ciphertext")
    }

    fun exists(path: String) = File(root, path).isFile

    /** Decrypts the file at [path]. */
    fun read(path: String): String = decryptFile(File(root, path).readBytes())

    /** Decrypts [entry] as the decryption for entry detail does, with the digest of the ciphertext on disk. */
    fun decrypt(entry: PassEntry): DecryptedEntry {
        val ciphertext = entry.encryptedFile.readBytes()
        val plaintext = decryptFile(ciphertext)
        return DecryptedEntry(parseCredentials(plaintext, entry.username), RawEntry(plaintext, ciphertext.ciphertextDigest()))
    }

    private fun decryptFile(ciphertext: ByteArray): String {
        val output = ByteArrayOutputStream()
        PGPainless
            .getInstance()
            .processMessage()
            .onInputStream(ciphertext.inputStream())
            .withOptions(ConsumerOptions.get().addDecryptionKey(key))
            .use { it.copyTo(output) }
        return output.toString(Charsets.UTF_8.name())
    }

    companion object {
        private const val NAME = "Alice Example"
        private const val EMAIL = "alice@example.com"

        /** Key generation is slow, so all tests share one key. */
        private val key: GpgPrivateKey by lazy {
            PGPainless.getInstance().generateKey().modernKeyRing("$NAME <$EMAIL>")
        }
    }
}

/** A [TestPassStore] in [directory] that runs all its work on the test scheduler. */
internal fun TestScope.testPassStore(directory: File) =
    TestPassStore(File(directory, "repo"), foregroundScope(), StandardTestDispatcher(testScheduler))
