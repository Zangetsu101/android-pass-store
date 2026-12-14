// SPDX-License-Identifier: GPL-3.0-or-later
package com.zangetsu101.pass.testing

import com.zangetsu101.pass.keymanagement.AuthSubkeyInfo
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
import org.gnupg.GnuPGDummyKeyUtil
import org.pgpainless.PGPainless
import java.math.BigInteger
import java.util.Date

internal const val GPG_PASSPHRASE = "correct"
internal const val GPG_UID = "Alice <alice@example.com>"

internal enum class EncryptionSubkey {
    NONE,
    VALID,

    /** It expired one day after [GPG_KEY_CREATED]. */
    EXPIRED,

    /** A GNU dummy stub with no private key, as on a smartcard. */
    STUB,
}

/** The creation date of the primary key and of the encryption subkey. */
internal val GPG_KEY_CREATED = Date(1_700_000_000_000L)

/**
 * The auth subkey of `armoredKey(authSubkeyDates = listOf(GPG_KEY_CREATED))`.
 * The key ID comes from `gpg --show-keys`, the ssh key from `gpg --export-ssh-key` and the fingerprint from `ssh-keygen -lf`.
 */
internal val GPG_AUTH_SUBKEY =
    AuthSubkeyInfo(
        keyId = "9ABC81E9134E952F".toULong(16).toLong(),
        sshPublicKey = "ssh-ed25519 AAAAC3NzaC1lZDI1NTE5AAAAIE/QmczUfXiT3+nsJEFOyw2bVCAjKq0w2RxGW+M8vmXE",
        sshFingerprint = "SHA256:n6+TV0ZtzhWDFiS1+f0Totraark50Pz4BZ8D103qpqQ",
        uid = GPG_UID,
        created = GPG_KEY_CREATED.time / 1000,
    )

private val PRIMARY_SEED = seed(0x10)
private val ENCRYPTION_SEED = seed(0x30)
private val SIGN_SEED = seed(0x50)
private val ECDSA_AUTH_SCALAR = BigInteger(1, seed(0x70))

/** The seed of the auth subkey at [index]. Its first byte has its high bit set, so the secret MPI has a leading sign byte. */
internal fun gpgAuthSeed(index: Int): ByteArray = seed(0xA0 + 0x20 * index)

private fun seed(first: Int): ByteArray = ByteArray(32) { (first + it).toByte() }

/**
 * An armored GPG secret key that is built from fixed seeds and dates, so its key IDs and SSH keys are the same in each run.
 * A `null` [passphrase] gives an unprotected key.
 * [encryptionSubkey] selects the kind of encryption [E] subkey in the key.
 */
internal fun armoredKey(
    passphrase: String? = GPG_PASSPHRASE,
    authSubkeyDates: List<Date> = emptyList(),
    authSeeds: List<ByteArray> = authSubkeyDates.indices.map(::gpgAuthSeed),
    encryptionSubkey: EncryptionSubkey = EncryptionSubkey.VALID,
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
            ed25519KeyPair(PRIMARY_SEED, GPG_KEY_CREATED),
            GPG_UID,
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
    val encryptionKeyId =
        if (encryptionSubkey ==
            EncryptionSubkey.NONE
        ) {
            null
        } else {
            addEncryptionSubkey(gen, expired = encryptionSubkey == EncryptionSubkey.EXPIRED)
        }
    signSubkeyDate?.let { created ->
        val signHashed = PGPSignatureSubpacketGenerator().apply { setKeyFlags(false, KeyFlags.SIGN_DATA) }.generate()
        gen.addSubKey(ed25519KeyPair(SIGN_SEED, created), signHashed, null, signerBuilder)
    }
    ecdsaAuthSubkeyDate?.let { created ->
        gen.addSubKey(ecdsaKeyPair(ECDSA_AUTH_SCALAR, created), authHashed, null)
    }
    val ring = gen.generateSecretKeyRing()
    if (encryptionKeyId == null || encryptionSubkey != EncryptionSubkey.STUB) return PGPainless.asciiArmor(ring)
    return PGPainless.asciiArmor(GnuPGDummyKeyUtil.modify(ring).removePrivateKeys(GnuPGDummyKeyUtil.KeyFilter.only(encryptionKeyId)))
}

// Real GPG keys that people use with pass always have an encryption [E] subkey. Import
// requires one, so the fixtures include it.
private fun addEncryptionSubkey(
    gen: PGPKeyRingGenerator,
    expired: Boolean,
): Long {
    val private = X25519PrivateKeyParameters(ENCRYPTION_SEED, 0)
    val encKp =
        BcPGPKeyPair(
            PublicKeyAlgorithmTags.ECDH,
            AsymmetricCipherKeyPair(private.generatePublicKey(), private),
            GPG_KEY_CREATED,
        )
    val encHashed =
        PGPSignatureSubpacketGenerator()
            .apply {
                setKeyFlags(false, KeyFlags.ENCRYPT_COMMS or KeyFlags.ENCRYPT_STORAGE)
                if (expired) setKeyExpirationTime(false, ONE_DAY_SECONDS)
            }.generate()
    // 3-arg overload signs the binding with the master key (the 4-arg form signs with the
    // subkey itself, which an encryption-only ECDH key can't do).
    gen.addSubKey(encKp, encHashed, null)
    return encKp.keyID
}

private const val ONE_DAY_SECONDS = 24 * 60 * 60L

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
