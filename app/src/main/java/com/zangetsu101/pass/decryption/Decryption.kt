// SPDX-License-Identifier: GPL-3.0-or-later
package com.zangetsu101.pass.decryption

import androidx.fragment.app.FragmentActivity
import com.zangetsu101.pass.passstore.CardDetails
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

    /** Line 1 as the editor and a copy see it: [CardDetails.number] for a Card Entry, or the password. */
    val secret: String get() = if (entry.isCard) text.card.number else text.login.password

    /** The new text with [secret] on line 1 and the [notes] from the editor, with the Round-trip rule. */
    fun edit(
        secret: String,
        notes: String,
    ): String = if (entry.isCard) text.card.edit(secret, notes) else text.login.edit(secret, notes)

    override fun toString() = "DecryptedEntry(${entry.path})"
}

internal fun ByteArray.ciphertextDigest(): ByteArray = MessageDigest.getInstance("SHA-256").digest(this)
