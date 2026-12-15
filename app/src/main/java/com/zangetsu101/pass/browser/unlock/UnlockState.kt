// SPDX-License-Identifier: GPL-3.0-or-later
package com.zangetsu101.pass.browser.unlock

import com.zangetsu101.pass.decryption.Credentials
import com.zangetsu101.pass.decryption.EntryNotes
import com.zangetsu101.pass.decryption.parseEntryNotes

internal sealed interface UnlockState {
    data object Idle : UnlockState

    data object Decrypting : UnlockState

    data object NeedsSession : UnlockState

    data class Decrypted(
        val path: String,
        val credentials: Credentials,
        val secretRevealed: Boolean = false,
        val copied: Copied? = null,
        val revealedFields: Set<Int> = emptySet(),
    ) : UnlockState {
        val notes: EntryNotes by lazy { parseEntryNotes(credentials.notes) }

        fun toggleSecret() = copy(secretRevealed = !secretRevealed)

        fun toggleField(index: Int) = copy(revealedFields = if (index in revealedFields) revealedFields - index else revealedFields + index)

        override fun toString() = "Decrypted($path)"
    }

    data class Failed(
        val message: String,
    ) : UnlockState
}
