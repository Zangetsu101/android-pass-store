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

/** The [ciphertextDigest] lets a later write check that the file did not change on disk. */
class DecryptedEntry(
    val entry: PassEntry,
    val text: EntryText,
    val ciphertextDigest: ByteArray,
) {
    val username: String get() = text.login.username ?: entry.username

    val secret: String get() = if (entry.isCard) text.card.number else text.login.password

    fun edit(
        secret: String,
        notes: String,
    ): String = if (entry.isCard) text.card.edit(secret, notes) else text.login.edit(secret, notes)

    override fun toString() = "DecryptedEntry(${entry.path})"
}

internal fun ByteArray.ciphertextDigest(): ByteArray = MessageDigest.getInstance("SHA-256").digest(this)
