// SPDX-License-Identifier: GPL-3.0-or-later
package com.zangetsu101.pass.browser.unlock

import com.zangetsu101.pass.decryption.DecryptedEntry
import com.zangetsu101.pass.otp.Otp
import com.zangetsu101.pass.passstore.NoteField

internal sealed interface UnlockState {
    data object Idle : UnlockState

    data object Decrypting : UnlockState

    data object NeedsSession : UnlockState

    data class Decrypted(
        val source: DecryptedEntry,
        val secretRevealed: Boolean = false,
        val copied: Copied? = null,
        val revealedFields: Set<Int> = emptySet(),
    ) : UnlockState {
        val path: String get() = source.entry.path
        val otp: Otp? get() = source.text.otp
        val fields: List<NoteField> get() = source.text.fields

        val secret: String get() = source.secret

        fun toggleSecret() = copy(secretRevealed = !secretRevealed)

        fun toggleField(index: Int) = copy(revealedFields = if (index in revealedFields) revealedFields - index else revealedFields + index)

        override fun toString() = "Decrypted($path)"
    }

    data class Failed(
        val message: String,
    ) : UnlockState
}
