// SPDX-License-Identifier: GPL-3.0-or-later
package com.zangetsu101.pass.keymanagement

import com.zangetsu101.pass.keymanagement.gpg.GpgKeyStoreImpl
import com.zangetsu101.pass.keymanagement.session.EndReason
import com.zangetsu101.pass.keymanagement.session.SessionOperations
import com.zangetsu101.pass.testing.FakeSessionOperations
import com.zangetsu101.pass.testing.InMemoryCryptoStore
import com.zangetsu101.pass.testing.armoredKey
import com.zangetsu101.pass.testing.testSshKeyStore
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.security.KeyStoreException

class KeyManagerTest {
    @Test
    fun `clearAllKeys deletes every key when the session cannot end, and then reports the failure`() {
        val session =
            object : SessionOperations by FakeSessionOperations() {
                override fun endSession(reason: EndReason) = throw KeyStoreException("the session key is locked")
            }
        val gpgKeyStore = GpgKeyStoreImpl(InMemoryCryptoStore()).apply { storeImportedGpgKey(armoredKey()) }
        val sshKeyStore = testSshKeyStore().apply { generateSshKey() }

        val failure = assertThrows<KeyStoreException> { KeyManager(session, setOf(gpgKeyStore, sshKeyStore)).clearAllKeys() }

        assertEquals("the session key is locked", failure.message)
        assertFalse(gpgKeyStore.exists())
        assertFalse(sshKeyStore.exists())
    }
}
