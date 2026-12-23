// SPDX-License-Identifier: GPL-3.0-or-later
package com.zangetsu101.pass.keymanagement

import com.zangetsu101.pass.keymanagement.gpg.GpgKeyStoreImpl
import com.zangetsu101.pass.testing.GPG_KEY_CREATED
import com.zangetsu101.pass.testing.GPG_PASSPHRASE
import com.zangetsu101.pass.testing.InMemoryCryptoStore
import com.zangetsu101.pass.testing.armoredKey
import io.kotest.property.Arb
import io.kotest.property.arbitrary.arbitrary
import io.kotest.property.checkAll
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Test

private const val CASES = 25

class AuthSubkeySeedPropertyTest {
    @Test
    fun `an imported ed25519 seed comes back unchanged`() =
        runTest {
            checkAll(CASES, seeds) { authSeed ->
                val gpgKeyStore = GpgKeyStoreImpl(InMemoryCryptoStore())
                gpgKeyStore.storeImportedGpgKey(
                    armoredKey(authSubkeyDates = listOf(GPG_KEY_CREATED), authSeeds = listOf(authSeed)),
                )
                val authSubkey = checkNotNull(gpgKeyStore.findAuthSubkey())

                val seed = gpgKeyStore.extractAuthSubkeySeed(GPG_PASSPHRASE, authSubkey.keyId)

                assertArrayEquals(authSeed, seed)
            }
        }
}

/** OpenPGP stores the seed as an MPI, which drops leading zero bytes. `BigInteger` adds a sign byte when the first bit is high. */
private val seeds: Arb<ByteArray> =
    arbitrary { rs ->
        val random = rs.random
        val seed = random.nextBytes(32)
        val leadingZeros = if (random.nextBoolean()) random.nextInt(1, 5) else 0
        val first = seed[leadingZeros].toInt()
        seed[leadingZeros] = (if (random.nextBoolean()) first or 0x80 else first and 0x7F).toByte()
        seed.fill(0, 0, leadingZeros)
        if (random.nextBoolean()) seed.fill(0, 32 - random.nextInt(1, 5), 32)
        seed
    }
