// SPDX-License-Identifier: GPL-3.0-or-later
package com.zangetsu101.pass.browser

import com.zangetsu101.pass.decryption.EditableEntry
import com.zangetsu101.pass.decryption.EntryEditSource
import com.zangetsu101.pass.decryption.RawEntry
import com.zangetsu101.pass.generator.GeneratorSettings
import com.zangetsu101.pass.generator.PasswordDraft
import com.zangetsu101.pass.passstore.EntryType
import com.zangetsu101.pass.passstore.PassEntry
import com.zangetsu101.pass.passstore.PasswordSource
import com.zangetsu101.pass.passstore.cardNumberDigits
import com.zangetsu101.pass.passstore.type
import java.util.Random

internal sealed interface SecretDraft {
    val secret: String

    data class Password(
        val draft: PasswordDraft,
    ) : SecretDraft {
        override val secret get() = draft.password

        override fun toString() = "SecretDraft.Password"
    }

    data class CardNumber(
        val digits: String,
    ) : SecretDraft {
        override val secret get() = digits

        override fun toString() = "SecretDraft.CardNumber"
    }
}

@ConsistentCopyVisibility
data class EntryEditorState internal constructor(
    internal val path: String,
    internal val source: EntryEditSource,
    internal val secretDraft: SecretDraft,
    val notes: String,
    val saving: Boolean = false,
    val error: String? = null,
) {
    val secret: String get() = secretDraft.secret
    internal val type
        get() =
            when (secretDraft) {
                is SecretDraft.Password -> EntryType.Login
                is SecretDraft.CardNumber -> EntryType.Card
            }
    private val originalSecret get() = source.entry.secret
    val secretChanged: Boolean get() = secret != if (type == EntryType.Card) cardNumberDigits(originalSecret) else originalSecret
    val notesChanged: Boolean get() = notes != source.entry.notes

    internal val plan: SavePlan
        get() {
            val password = (secretDraft as? SecretDraft.Password)?.draft
            // An unchanged secret keeps its original form, such as a card number with spaces.
            val secretToSave = if (secretChanged) secret else originalSecret
            // `pass generate -i` changes only line 1, so a save that also changes the notes is a `pass edit`.
            return if (password != null && password.generated && secretChanged && !notesChanged) {
                SavePlan(PassCommand.generateInPlace(path, password.settings), PasswordSource.Generated, secretToSave)
            } else {
                SavePlan(PassCommand.insert(path, multiline = true, force = true), PasswordSource.Given, secretToSave)
            }
        }

    val changed: Boolean get() = secretChanged || notesChanged
    val hasOtp: Boolean get() = source.entry.hasOtp

    internal fun updatePassword(password: String) = updatePasswordDraft { it.type(password) }

    internal fun regeneratePassword(random: Random) = updatePasswordDraft { it.regenerate(random) }

    internal fun updateGenerator(
        settings: GeneratorSettings,
        random: Random,
    ) = updatePasswordDraft { it.withSettings(settings, random) }

    internal fun updateCardNumber(number: String): EntryEditorState =
        if (secretDraft is SecretDraft.CardNumber) {
            copy(
                secretDraft = SecretDraft.CardNumber(cardNumberDigits(number)),
                error = null,
            )
        } else {
            this
        }

    internal fun updateNotes(notes: String) = copy(notes = notes, error = null)

    internal fun validationError(): String? =
        if (plan.secret.isEmpty() && originalSecret.isNotEmpty()) "${type.secretLabel} cannot be empty" else null

    private fun updatePasswordDraft(update: (PasswordDraft) -> PasswordDraft): EntryEditorState {
        val password = secretDraft as? SecretDraft.Password ?: return this
        return copy(secretDraft = SecretDraft.Password(update(password.draft)), error = null)
    }

    override fun toString(): String = "EntryEditorState"

    internal companion object {
        fun from(
            entry: PassEntry,
            rawEntry: RawEntry,
        ): EntryEditorState {
            val editable = EditableEntry(rawEntry.plaintext)
            val secret =
                if (entry.type == EntryType.Card) {
                    SecretDraft.CardNumber(cardNumberDigits(editable.secret))
                } else {
                    SecretDraft.Password(PasswordDraft(editable.secret))
                }
            return EntryEditorState(
                entry.path.removeSuffix(".gpg"),
                EntryEditSource(editable, rawEntry.ciphertextDigest),
                secret,
                editable.notes,
            )
        }
    }
}
