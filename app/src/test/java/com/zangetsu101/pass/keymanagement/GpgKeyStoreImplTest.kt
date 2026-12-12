// SPDX-License-Identifier: GPL-3.0-or-later
package com.zangetsu101.pass.keymanagement

import com.zangetsu101.pass.keymanagement.crypto.PlainCryptoStore
import com.zangetsu101.pass.keymanagement.gpg.GpgImportReaderImpl
import com.zangetsu101.pass.keymanagement.gpg.GpgKeyInspector
import com.zangetsu101.pass.keymanagement.gpg.GpgKeyStoreImpl
import com.zangetsu101.pass.keymanagement.gpg.KeyImportError
import com.zangetsu101.pass.keymanagement.gpg.importvalidation.EncryptionSubkeyValidation
import com.zangetsu101.pass.keymanagement.gpg.importvalidation.PassphraseProtectionValidation
import com.zangetsu101.pass.keymanagement.gpg.importvalidation.PrivateKeyMaterialValidation
import com.zangetsu101.pass.keymanagement.gpg.importvalidation.SubkeyValidityValidation
import com.zangetsu101.pass.keymanagement.session.SessionError
import com.zangetsu101.pass.validation.ValidationResult
import org.bouncycastle.asn1.sec.SECObjectIdentifiers
import org.bouncycastle.asn1.x9.ECNamedCurveTable
import org.bouncycastle.bcpg.HashAlgorithmTags
import org.bouncycastle.bcpg.PublicKeyAlgorithmTags
import org.bouncycastle.bcpg.SymmetricKeyAlgorithmTags
import org.bouncycastle.bcpg.sig.KeyFlags
import org.bouncycastle.crypto.AsymmetricCipherKeyPair
import org.bouncycastle.crypto.params.ECNamedDomainParameters
import org.bouncycastle.crypto.params.ECPrivateKeyParameters
import org.bouncycastle.crypto.params.ECPublicKeyParameters
import org.bouncycastle.crypto.params.Ed25519PrivateKeyParameters
import org.bouncycastle.crypto.params.X25519PrivateKeyParameters
import org.bouncycastle.openpgp.PGPKeyRingGenerator
import org.bouncycastle.openpgp.PGPSignature
import org.bouncycastle.openpgp.PGPSignatureSubpacketGenerator
import org.bouncycastle.openpgp.operator.bc.BcPBESecretKeyEncryptorBuilder
import org.bouncycastle.openpgp.operator.bc.BcPGPContentSignerBuilder
import org.bouncycastle.openpgp.operator.bc.BcPGPDigestCalculatorProvider
import org.bouncycastle.openpgp.operator.bc.BcPGPKeyPair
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
import java.math.BigInteger
import java.util.Date

private class InMemoryPlainCryptoStore : PlainCryptoStore {
    private var data: ByteArray? = null

    override fun store(data: ByteArray) {
        this.data = data.copyOf()
    }

    override fun get(): ByteArray = checkNotNull(data) { "Nothing stored" }

    override fun exists(): Boolean = data != null

    override fun delete() {
        data = null
    }
}

private const val PASSPHRASE = "correct"
private const val UID = "Alice <alice@example.com>"

private val OLDEST = Date(1_700_000_000_000L)
private val MIDDLE = Date(1_710_000_000_000L)
private val NEWEST = Date(1_720_000_000_000L)
private val NEWER_THAN_ALL = Date(1_730_000_000_000L)

private val PRIMARY_SEED = seed(0x10)
private val ENCRYPTION_SEED = seed(0x30)
private val SIGN_SEED = seed(0x50)
private val ECDSA_AUTH_SCALAR = BigInteger(1, seed(0x70))

// The first byte of each auth seed has its high bit set, so the secret MPI has a leading sign byte.
private fun authSeed(index: Int): ByteArray = seed(0xA0 + 0x20 * index)

private fun seed(first: Int): ByteArray = ByteArray(32) { (first + it).toByte() }

// The secret MPI drops leading zero bytes, so this seed has a short MPI.
private fun seedWithLeadingZeros(zeros: Int): ByteArray = ByteArray(32) { if (it < zeros) 0 else (0x40 + it).toByte() }

private fun keyId(hex: String): Long = hex.toULong(16).toLong()

class GpgKeyStoreImplTest {
    private lateinit var gpgKeyStore: GpgKeyStoreImpl
    private lateinit var importReader: GpgImportReaderImpl
    private lateinit var inspector: GpgKeyInspector

    @BeforeEach
    fun setup() {
        importReader = GpgImportReaderImpl()
        inspector = GpgKeyInspector()
        gpgKeyStore = GpgKeyStoreImpl(InMemoryPlainCryptoStore(), importReader, inspector)
    }

    private fun importAndStore(armoredKey: String) {
        validateOrThrow(armoredKey)
        gpgKeyStore.storeImportedGpgKey(armoredKey)
    }

    private fun validateOrThrow(armoredKey: String) {
        val candidate = importReader.parseCandidate(armoredKey)
        val validations =
            listOf(
                EncryptionSubkeyValidation(inspector),
                SubkeyValidityValidation(inspector),
                PrivateKeyMaterialValidation(inspector),
                PassphraseProtectionValidation(),
            )
        validations.forEach { validation ->
            when (val result = validation.validate(candidate)) {
                ValidationResult.Passed, ValidationResult.Neutral -> Unit
                is ValidationResult.Failed -> throw result.error
            }
        }
    }

    @Test
    fun `storeImportedGpgKey stores the armored key unchanged`() {
        val armored = armoredKey()

        importAndStore(armored)

        assertEquals(armored, String(gpgKeyStore.get(), Charsets.UTF_8))
    }

    @Test
    fun `import rejects a key without a passphrase with NoPassphrase`() {
        assertThrows<KeyImportError.NoPassphrase> {
            importAndStore(armoredKey(passphrase = null))
        }
    }

    @Test
    fun `import rejects malformed text with Malformed`() {
        assertThrows<KeyImportError.Malformed> {
            importAndStore("not a pgp key at all")
        }
    }

    @Test
    fun `import rejects a key without an encryption subkey with NoEncryptionKey`() {
        assertThrows<KeyImportError.NoEncryptionKey> {
            importAndStore(armoredKey(includeEncryption = false))
        }
    }

    @Test
    fun `validatePassphrase with correct passphrase does not throw`() {
        importAndStore(armoredKey())
        gpgKeyStore.validatePassphrase(PASSPHRASE)
    }

    @Test
    fun `validatePassphrase with wrong passphrase throws WrongPassphrase`() {
        importAndStore(armoredKey())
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
        importAndStore(armored)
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

        val unlockedKey = gpgKeyStore.loadAndUnlock(PASSPHRASE)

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
        importAndStore(armoredKey())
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
        importAndStore(armoredKey())

        assertEquals(Pair("B60C 36B4", UID), gpgKeyStore.getGpgKeyInfo())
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
        importAndStore(armoredKey())

        assertNull(gpgKeyStore.findAuthSubkey())
    }

    @Test
    fun `findAuthSubkey returns the SSH public key and fingerprint of an ed25519 auth subkey`() {
        importAndStore(armoredKey(authSubkeyDates = listOf(OLDEST)))

        assertEquals(
            AuthSubkeyInfo(
                keyId = keyId("9ABC81E9134E952F"),
                sshPublicKey = "ssh-ed25519 AAAAC3NzaC1lZDI1NTE5AAAAIE/QmczUfXiT3+nsJEFOyw2bVCAjKq0w2RxGW+M8vmXE",
                sshFingerprint = "SHA256:n6+TV0ZtzhWDFiS1+f0Totraark50Pz4BZ8D103qpqQ",
                uid = UID,
                created = 1_700_000_000L,
            ),
            gpgKeyStore.findAuthSubkey(),
        )
    }

    @Test
    fun `findAuthSubkey picks the newest ed25519 auth subkey and skips newer keys that do not qualify`() {
        importAndStore(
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
        importAndStore(armoredKey(authSubkeyDates = listOf(OLDEST)))
        val authSubkey = checkNotNull(gpgKeyStore.findAuthSubkey())

        val seed = gpgKeyStore.extractAuthSubkeySeed(PASSPHRASE, authSubkey.keyId)

        assertArrayEquals(authSeed(0), seed)
    }

    @ParameterizedTest(name = "{0} leading zero bytes")
    @ValueSource(ints = [1, 2])
    fun `extractAuthSubkeySeed returns a seed that starts with zero bytes`(zeros: Int) {
        val authSeed = seedWithLeadingZeros(zeros)
        importAndStore(armoredKey(authSubkeyDates = listOf(OLDEST), authSeeds = listOf(authSeed)))
        val authSubkey = checkNotNull(gpgKeyStore.findAuthSubkey())

        val seed = gpgKeyStore.extractAuthSubkeySeed(PASSPHRASE, authSubkey.keyId)

        assertArrayEquals(authSeed, seed)
    }

    @Test
    fun `extractAuthSubkeySeed throws WrongPassphrase for incorrect passphrase`() {
        importAndStore(armoredKey(authSubkeyDates = listOf(OLDEST)))
        val authSubkey = checkNotNull(gpgKeyStore.findAuthSubkey())

        assertThrows<SessionError.WrongPassphrase> {
            gpgKeyStore.extractAuthSubkeySeed("wrong", authSubkey.keyId)
        }
    }

    private fun armoredKey(
        passphrase: String? = PASSPHRASE,
        authSubkeyDates: List<Date> = emptyList(),
        authSeeds: List<ByteArray> = authSubkeyDates.indices.map(::authSeed),
        includeEncryption: Boolean = true,
        signSubkeyDate: Date? = null,
        ecdsaAuthSubkeyDate: Date? = null,
    ): String {
        val signerBuilder = BcPGPContentSignerBuilder(PublicKeyAlgorithmTags.EDDSA_LEGACY, HashAlgorithmTags.SHA256)
        val keyEncryptor =
            passphrase?.let {
                BcPBESecretKeyEncryptorBuilder(SymmetricKeyAlgorithmTags.AES_256).build(it.toCharArray())
            }
        val gen =
            PGPKeyRingGenerator(
                PGPSignature.POSITIVE_CERTIFICATION,
                ed25519KeyPair(PRIMARY_SEED, OLDEST),
                UID,
                BcPGPDigestCalculatorProvider().get(HashAlgorithmTags.SHA1),
                null,
                null,
                signerBuilder,
                keyEncryptor,
            )
        val authHashed =
            PGPSignatureSubpacketGenerator()
                .apply {
                    setKeyFlags(false, KeyFlags.AUTHENTICATION)
                }.generate()
        authSubkeyDates.forEachIndexed { index, created ->
            gen.addSubKey(ed25519KeyPair(authSeeds[index], created), authHashed, null, signerBuilder)
        }
        if (includeEncryption) addEncryptionSubkey(gen)
        signSubkeyDate?.let { created ->
            val signHashed = PGPSignatureSubpacketGenerator().apply { setKeyFlags(false, KeyFlags.SIGN_DATA) }.generate()
            gen.addSubKey(ed25519KeyPair(SIGN_SEED, created), signHashed, null, signerBuilder)
        }
        ecdsaAuthSubkeyDate?.let { created ->
            gen.addSubKey(ecdsaKeyPair(ECDSA_AUTH_SCALAR, created), authHashed, null)
        }
        return PGPainless.asciiArmor(gen.generateSecretKeyRing())
    }

    // Real GPG keys that people use with pass always have an encryption [E] subkey. Import
    // requires one, so the fixtures include it.
    private fun addEncryptionSubkey(gen: PGPKeyRingGenerator) {
        val private = X25519PrivateKeyParameters(ENCRYPTION_SEED, 0)
        val encKp =
            BcPGPKeyPair(
                PublicKeyAlgorithmTags.ECDH,
                AsymmetricCipherKeyPair(private.generatePublicKey(), private),
                OLDEST,
            )
        val encHashed =
            PGPSignatureSubpacketGenerator()
                .apply {
                    setKeyFlags(false, KeyFlags.ENCRYPT_COMMS or KeyFlags.ENCRYPT_STORAGE)
                }.generate()
        // 3-arg overload signs the binding with the master key (the 4-arg form signs with the
        // subkey itself, which an encryption-only ECDH key can't do).
        gen.addSubKey(encKp, encHashed, null)
    }

    private fun ecdsaKeyPair(
        scalar: BigInteger,
        created: Date,
    ): BcPGPKeyPair {
        val curve = ECNamedCurveTable.getByName("P-256")
        val domain = ECNamedDomainParameters(SECObjectIdentifiers.secp256r1, curve)
        val public = ECPublicKeyParameters(curve.g.multiply(scalar).normalize(), domain)
        return BcPGPKeyPair(
            PublicKeyAlgorithmTags.ECDSA,
            AsymmetricCipherKeyPair(public, ECPrivateKeyParameters(scalar, domain)),
            created,
        )
    }

    private fun ed25519KeyPair(
        seed: ByteArray,
        created: Date,
    ): BcPGPKeyPair {
        val private = Ed25519PrivateKeyParameters(seed, 0)
        return BcPGPKeyPair(
            PublicKeyAlgorithmTags.EDDSA_LEGACY,
            AsymmetricCipherKeyPair(private.generatePublicKey(), private),
            created,
        )
    }
}
