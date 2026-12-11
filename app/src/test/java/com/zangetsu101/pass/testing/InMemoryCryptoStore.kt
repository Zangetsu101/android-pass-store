// SPDX-License-Identifier: GPL-3.0-or-later
package com.zangetsu101.pass.testing

import com.zangetsu101.pass.keymanagement.crypto.PlainCryptoStore

/** Keeps the bytes in memory, in place of the Android Keystore. */
internal class InMemoryCryptoStore : PlainCryptoStore {
    private var data: ByteArray? = null

    override fun store(data: ByteArray) {
        this.data = data.copyOf()
    }

    override fun get(): ByteArray = checkNotNull(data) { "nothing is stored" }.copyOf()

    override fun exists() = data != null

    override fun delete() {
        data = null
    }
}
