// SPDX-License-Identifier: GPL-3.0-or-later
package com.zangetsu101.pass.decryption

import androidx.fragment.app.FragmentActivity
import com.zangetsu101.pass.passstore.EntryText
import com.zangetsu101.pass.passstore.PassEntry
import java.security.MessageDigest

interface Decryption {
    @Throws(DecryptionError::class)
    suspend fun decrypt(
        entry: PassEntry,
        activity: FragmentActivity,
    ): DecryptedEntry
}

/** One entry after a decrypt. The [ciphertextDigest] lets a later write check that the file did not change on disk. */
class DecryptedEntry(
    val entry: PassEntry,
    val text: EntryText,
    val ciphertextDigest: ByteArray,
) {
    /** The Username Line wins over the file name. */
    val username: String get() = text.login.username ?: entry.username

    override fun toString() = "DecryptedEntry(${entry.path})"
}

internal fun ByteArray.ciphertextDigest(): ByteArray = MessageDigest.getInstance("SHA-256").digest(this)
