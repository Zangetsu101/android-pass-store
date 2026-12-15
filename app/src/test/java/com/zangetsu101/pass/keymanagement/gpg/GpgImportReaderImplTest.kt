// SPDX-License-Identifier: GPL-3.0-or-later
package com.zangetsu101.pass.keymanagement.gpg

import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.pgpainless.PGPainless

class GpgImportReaderImplTest {
    private val importReader = GpgImportReaderImpl()

    @Test
    fun `armor turns a binary secret key into an armored key with the same bytes`() {
        val key = PGPainless.getInstance().generateKey().modernKeyRing("Test <test@example.com>")
        val binary = key.pgpSecretKeyRing.encoded

        val armored = importReader.armor(binary)

        val parsed =
            PGPainless
                .getInstance()
                .readKey()
                .parseKey(armored)
                .pgpSecretKeyRing
        assertArrayEquals(binary, parsed.encoded)
    }

    @Test
    fun `armor rejects a public key ring as Malformed`() {
        val key = PGPainless.getInstance().generateKey().modernKeyRing("Test <test@example.com>")
        val publicOnly = key.pgpPublicKeyRing.encoded

        assertThrows<KeyImportError.Malformed> { importReader.armor(publicOnly) }
    }
}
