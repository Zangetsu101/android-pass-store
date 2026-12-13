// SPDX-License-Identifier: GPL-3.0-or-later
package com.zangetsu101.pass.passstore

import com.zangetsu101.pass.keymanagement.gpg.PublicKeySource
import org.bouncycastle.openpgp.PGPPublicKeyRing
import org.bouncycastle.openpgp.PGPSecretKeyRing
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import org.pgpainless.PGPainless
import org.pgpainless.algorithm.KeyFlag
import org.pgpainless.decryption_verification.ConsumerOptions
import org.pgpainless.decryption_verification.MessageInspector
import org.pgpainless.key.generation.KeySpec
import org.pgpainless.key.generation.type.KeyType
import org.pgpainless.key.generation.type.eddsa_legacy.EdDSALegacyCurve
import org.pgpainless.key.generation.type.xdh_legacy.XDHLegacySpec
import java.io.File
import java.nio.file.Files

class EntryEncryptionTest {
    @TempDir lateinit var root: File

    private val pgp = PGPainless.getInstance()
    private val key = pgp.generateKey().modernKeyRing("Alice Example <alice@example.com>")
    private val ring = key.pgpSecretKeyRing
    private val encryption = EntryEncryption(publicKeySource(ring, ring.keyIds()))
    private val path = "team/example.com/alice.gpg"

    @Test
    fun `recipient in the entry folder wins and matches the encryption subkey ID`() {
        recipients("", "other@example.com")
        recipients("team", "other@example.com")
        val subkey = ring.publicKeys.asSequence().first { !it.isMasterKey && it.isEncryptionKey }
        recipients("team/example.com", "0x%016X".format(subkey.keyID))

        assertRoundTrip()
    }

    @Test
    fun `recipient in the parent folder matches the primary fingerprint`() {
        recipients("", "other@example.com")
        recipients("team", ring.publicKey.fingerprint.joinToString("") { "%02x".format(it) })

        assertRoundTrip()
    }

    @Test
    fun `root recipients can match by email and primary long key ID`() {
        recipients("", "Alice@EXAMPLE.com\n%016X\n".format(ring.publicKey.keyID))

        assertRoundTrip()
    }

    @Test
    fun `a recipient in angle brackets matches the email`() {
        recipients("", "<alice@example.com>")

        assertRoundTrip()
    }

    @Test
    fun `comment lines are skipped and a repeated recipient counts once`() {
        recipients("", "# team keys\nalice@example.com\nbob@example.com\nbob@example.com\n")

        val failure = assertThrows(EntrySaveError::class.java) { encryption.encrypt(root, path, "password") }
        assertEquals("store is shared with 1 other key · can't encrypt for them yet", failure.message)
    }

    @Test
    fun `the author is the name and the email of the first user id`() {
        assertEquals("Alice Example" to "alice@example.com", encryption.author().let { it.name to it.emailAddress })
    }

    @ParameterizedTest
    @ValueSource(strings = ["alice@example.com", "<alice@example.com>", "Alice Example"])
    fun `a first user id with no name or no email has no author`(uid: String) {
        val ring = pgp.generateKey().modernKeyRing(uid).pgpSecretKeyRing

        val failure = assertThrows(EntrySaveError::class.java) { EntryEncryption(publicKeySource(ring, ring.keyIds())).author() }
        assertEquals("first gpg user id needs a name and email", failure.message)
    }

    @Test
    fun `an entry is encrypted only to the encryption subkeys with private key material`() {
        val ring =
            pgp
                .buildKey()
                .setPrimaryKey(KeySpec.getBuilder(KeyType.EDDSA_LEGACY(EdDSALegacyCurve._Ed25519), KeyFlag.CERTIFY_OTHER).build())
                .addSubkey(encryptionSubkey())
                .addSubkey(encryptionSubkey())
                .addUserId("Alice Example <alice@example.com>")
                .build()
                .pgpSecretKeyRing
        val (stub, available) =
            ring.publicKeys
                .asSequence()
                .filter { !it.isMasterKey }
                .map { it.keyID }
                .toList()
        recipients("", "alice@example.com")

        val ciphertext = EntryEncryption(publicKeySource(ring, ring.keyIds() - stub)).encrypt(root, path, "password")

        assertEquals(listOf(available), MessageInspector().determineEncryptionInfoForMessage(ciphertext.inputStream()).keyIds)
    }

    private fun encryptionSubkey() =
        KeySpec.getBuilder(KeyType.XDH_LEGACY(XDHLegacySpec._X25519), KeyFlag.ENCRYPT_COMMS, KeyFlag.ENCRYPT_STORAGE).build()

    private fun PGPSecretKeyRing.keyIds() = map { it.publicKey.keyID }.toSet()

    private fun publicKeySource(
        ring: PGPSecretKeyRing,
        available: Set<Long>,
    ) = PublicKeySource(PGPPublicKeyRing(ring.publicKeys.asSequence().toList()), available)

    @Test
    fun `shared recipients block encryption even when the root allows it`() {
        recipients("", "alice@example.com")
        recipients("team", "alice@example.com\nbob@example.com\ncarol@example.com")

        val failure = assertThrows(EntrySaveError::class.java) { encryption.encrypt(root, path, "password") }
        assertEquals("team/ is shared with 2 other keys · can't encrypt for them yet", failure.message)
    }

    @Test
    fun `missing recipients block encryption`() {
        val failure = assertThrows(EntrySaveError::class.java) { encryption.encrypt(root, path, "password") }
        assertEquals("missing .gpg-id · cannot encrypt", failure.message)
    }

    @Test
    fun `one unknown recipient is named in the rejection`() {
        recipients("", "alice@example.com\nbob@example.com")

        val failure = assertThrows(EntrySaveError::class.java) { encryption.encrypt(root, path, "password") }
        assertEquals("store is shared with 1 other key · can't encrypt for them yet", failure.message)
    }

    @Test
    fun `an empty or linked recipient file blocks the save instead of falling back`() {
        recipients("", "alice@example.com")
        recipients("team", "")
        val empty = assertThrows(EntrySaveError::class.java) { encryption.encrypt(root, path, "password") }
        assertEquals("empty .gpg-id · cannot encrypt", empty.message)

        val nearest = File(root, "team/.gpg-id").toPath()
        Files.delete(nearest)
        Files.createSymbolicLink(nearest, File(root, ".gpg-id").toPath())
        val linked = assertThrows(EntrySaveError::class.java) { encryption.encrypt(root, path, "password") }
        assertEquals("cannot read .gpg-id", linked.message)
    }

    private fun assertRoundTrip() {
        val plaintext = "secret\r\nnotes  \r\n"
        val ciphertext = encryption.encrypt(root, path, plaintext)
        val input =
            pgp
                .processMessage()
                .onInputStream(ciphertext.inputStream())
                .withOptions(ConsumerOptions.get().addDecryptionKey(key))
        assertEquals(plaintext, input.use { it.readBytes().decodeToString() })
    }

    private fun recipients(
        folder: String,
        contents: String,
    ) {
        File(root, folder).mkdirs()
        File(File(root, folder), ".gpg-id").writeText(contents)
    }
}
