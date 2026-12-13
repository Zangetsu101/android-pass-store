// SPDX-License-Identifier: GPL-3.0-or-later
package com.zangetsu101.pass.keymanagement

import com.zangetsu101.pass.keymanagement.gpg.GpgKeyStoreImpl
import com.zangetsu101.pass.keymanagement.session.SessionError
import com.zangetsu101.pass.testing.GPG_AUTH_SUBKEY
import com.zangetsu101.pass.testing.GPG_KEY_CREATED
import com.zangetsu101.pass.testing.GPG_PASSPHRASE
import com.zangetsu101.pass.testing.GPG_UID
import com.zangetsu101.pass.testing.InMemoryCryptoStore
import com.zangetsu101.pass.testing.armoredKey
import com.zangetsu101.pass.testing.gpgAuthSeed
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import org.pgpainless.PGPainless
import org.pgpainless.decryption_verification.ConsumerOptions
import org.pgpainless.encryption_signing.EncryptionOptions
import org.pgpainless.encryption_signing.ProducerOptions
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.Date

private val OLDEST = GPG_KEY_CREATED
private val MIDDLE = Date(1_710_000_000_000L)
private val NEWEST = Date(1_720_000_000_000L)
private val NEWER_THAN_ALL = Date(1_730_000_000_000L)

// The secret MPI drops leading zero bytes, so this seed has a short MPI.
private fun seedWithLeadingZeros(zeros: Int): ByteArray = ByteArray(32) { if (it < zeros) 0 else (0x40 + it).toByte() }

private fun keyId(hex: String): Long = hex.toULong(16).toLong()

class GpgKeyStoreImplTest {
    private lateinit var gpgKeyStore: GpgKeyStoreImpl

    @BeforeEach
    fun setup() {
        gpgKeyStore = GpgKeyStoreImpl(InMemoryCryptoStore())
    }

    @Test
    fun `storeImportedGpgKey stores the armored key unchanged`() {
        val armored = armoredKey()

        gpgKeyStore.storeImportedGpgKey(armored)

        assertEquals(armored, String(gpgKeyStore.get(), Charsets.UTF_8))
    }

    @Test
    fun `validatePassphrase with correct passphrase does not throw`() {
        gpgKeyStore.storeImportedGpgKey(armoredKey())
        gpgKeyStore.validatePassphrase(GPG_PASSPHRASE)
    }

    @Test
    fun `validatePassphrase with wrong passphrase throws WrongPassphrase`() {
        gpgKeyStore.storeImportedGpgKey(armoredKey())
        assertThrows<SessionError.WrongPassphrase> {
            gpgKeyStore.validatePassphrase("wrong")
        }
    }

    @Test
    fun `validatePassphrase with no GPG key throws IllegalStateException`() {
        assertThrows<IllegalStateException> {
            gpgKeyStore.validatePassphrase("any")
        }
    }

    @Test
    fun `loadAndUnlock with correct passphrase returns key usable for decryption`() {
        val armored = armoredKey()
        gpgKeyStore.storeImportedGpgKey(armored)
        val recipient = PGPainless().readKey().parseKey(armored)

        val plaintext = "secret-test-content"
        val ciphertext =
            ByteArrayOutputStream()
                .also { buf ->
                    val encStream =
                        PGPainless()
                            .generateMessage()
                            .onOutputStream(buf)
                            .withOptions(
                                ProducerOptions.encrypt(
                                    EncryptionOptions.encryptCommunications().addRecipient(recipient),
                                ),
                            )
                    encStream.use { it.write(plaintext.toByteArray()) }
                }.toByteArray()

        val unlockedKey = gpgKeyStore.loadAndUnlock(GPG_PASSPHRASE)

        val output = ByteArrayOutputStream()
        val decryptStream =
            PGPainless()
                .processMessage()
                .onInputStream(ByteArrayInputStream(ciphertext))
                .withOptions(ConsumerOptions.get().addDecryptionKey(unlockedKey))
        decryptStream.use { it.copyTo(output) }

        assertEquals(plaintext, output.toString(Charsets.UTF_8.name()))
    }

    @Test
    fun `loadAndUnlock with wrong passphrase throws WrongPassphrase`() {
        gpgKeyStore.storeImportedGpgKey(armoredKey())
        assertThrows<SessionError.WrongPassphrase> {
            gpgKeyStore.loadAndUnlock("wrong")
        }
    }

    @Test
    fun `getGpgKeyInfo returns null when no key stored`() {
        assertNull(gpgKeyStore.getGpgKeyInfo())
    }

    @Test
    fun `getGpgKeyInfo returns the short key ID and the user ID of the primary key`() {
        gpgKeyStore.storeImportedGpgKey(armoredKey())

        assertEquals(Pair("B60C 36B4", GPG_UID), gpgKeyStore.getGpgKeyInfo())
    }

    @Test
    fun `getGpgKeyInfo returns null for corrupted stored data`() {
        gpgKeyStore.store("corrupted content - not a valid pgp key".toByteArray())

        assertNull(gpgKeyStore.getGpgKeyInfo())
    }

    @Test
    fun `findAuthSubkey returns null when no key stored`() {
        assertNull(gpgKeyStore.findAuthSubkey())
    }

    @Test
    fun `findAuthSubkey returns null when key has no auth subkey`() {
        gpgKeyStore.storeImportedGpgKey(armoredKey())

        assertNull(gpgKeyStore.findAuthSubkey())
    }

    @Test
    fun `findAuthSubkey returns the SSH public key and fingerprint of an ed25519 auth subkey`() {
        gpgKeyStore.storeImportedGpgKey(armoredKey(authSubkeyDates = listOf(OLDEST)))

        assertEquals(GPG_AUTH_SUBKEY, gpgKeyStore.findAuthSubkey())
    }

    @Test
    fun `findAuthSubkey picks the newest ed25519 auth subkey and skips newer keys that do not qualify`() {
        gpgKeyStore.storeImportedGpgKey(
            armoredKey(
                authSubkeyDates = listOf(MIDDLE, NEWEST, OLDEST),
                signSubkeyDate = NEWER_THAN_ALL,
                ecdsaAuthSubkeyDate = NEWER_THAN_ALL,
            ),
        )

        val info = checkNotNull(gpgKeyStore.findAuthSubkey())

        assertEquals(keyId("6DB74226A6EC2917") to 1_720_000_000L, info.keyId to info.created)
    }

    @Test
    fun `extractAuthSubkeySeed returns a seed whose first byte has its high bit set`() {
        gpgKeyStore.storeImportedGpgKey(armoredKey(authSubkeyDates = listOf(OLDEST)))
        val authSubkey = checkNotNull(gpgKeyStore.findAuthSubkey())

        val seed = gpgKeyStore.extractAuthSubkeySeed(GPG_PASSPHRASE, authSubkey.keyId)

        assertArrayEquals(gpgAuthSeed(0), seed)
    }

    @ParameterizedTest(name = "{0} leading zero bytes")
    @ValueSource(ints = [1, 2])
    fun `extractAuthSubkeySeed returns a seed that starts with zero bytes`(zeros: Int) {
        val authSeed = seedWithLeadingZeros(zeros)
        gpgKeyStore.storeImportedGpgKey(armoredKey(authSubkeyDates = listOf(OLDEST), authSeeds = listOf(authSeed)))
        val authSubkey = checkNotNull(gpgKeyStore.findAuthSubkey())

        val seed = gpgKeyStore.extractAuthSubkeySeed(GPG_PASSPHRASE, authSubkey.keyId)

        assertArrayEquals(authSeed, seed)
    }

    @Test
    fun `extractAuthSubkeySeed throws WrongPassphrase for incorrect passphrase`() {
        gpgKeyStore.storeImportedGpgKey(armoredKey(authSubkeyDates = listOf(OLDEST)))
        val authSubkey = checkNotNull(gpgKeyStore.findAuthSubkey())

        assertThrows<SessionError.WrongPassphrase> {
            gpgKeyStore.extractAuthSubkeySeed("wrong", authSubkey.keyId)
        }
    }
}
