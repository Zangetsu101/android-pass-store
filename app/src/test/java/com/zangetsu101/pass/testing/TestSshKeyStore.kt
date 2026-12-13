// SPDX-License-Identifier: GPL-3.0-or-later
package com.zangetsu101.pass.testing

import com.zangetsu101.pass.keymanagement.ssh.SshKeyStoreImpl
import com.zangetsu101.pass.keymanagement.ssh.ed25519KeyPair

/**
 * A real [SshKeyStoreImpl] over in-memory stores.
 * Each new key comes from a fixed seed: 32 bytes of 0x01 for the first key, 32 bytes of 0x02 for the second, and so on.
 */
internal fun testSshKeyStore(): SshKeyStoreImpl {
    var next = 1
    return SshKeyStoreImpl(InMemoryCryptoStore(), InMemoryCryptoStore()) { ed25519KeyPair(ByteArray(32) { next.toByte() }).also { next++ } }
}
