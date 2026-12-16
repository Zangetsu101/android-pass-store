// SPDX-License-Identifier: GPL-3.0-or-later
package com.zangetsu101.pass.browser.edit

import com.zangetsu101.pass.browser.editor.PassCommand
import com.zangetsu101.pass.browser.editor.SavePlan
import com.zangetsu101.pass.decryption.DecryptedEntry
import com.zangetsu101.pass.generator.GeneratorSettings
import com.zangetsu101.pass.generator.PasswordDraft
import com.zangetsu101.pass.passstore.EntryType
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
        val number: String,
    ) : SecretDraft {
        override val secret get() = number

        override fun toString() = "SecretDraft.CardNumber"
    }
}

internal data class EntryEditorState(
    val path: String,
    val source: DecryptedEntry,
    val secretDraft: SecretDraft,
    val notes: String,
    val saving: Boolean = false,
    val error: String? = null,
) {
    val secret: String get() = secretDraft.secret
    val type
        get() =
            when (secretDraft) {
                is SecretDraft.Password -> EntryType.Login
                is SecretDraft.CardNumber -> EntryType.Card
            }
    private val originalSecret get() = if (type == EntryType.Card) source.text.card.number else source.text.login.password
    val secretChanged: Boolean get() = secret != originalSecret
    val notesChanged: Boolean get() = notes != source.text.notes

    val plan: SavePlan
        get() {
            val password = (secretDraft as? SecretDraft.Password)?.draft
            // `pass generate -i` changes only line 1, so a save that also changes the notes is a `pass edit`.
            return if (password != null && password.generated && secretChanged && !notesChanged) {
                SavePlan(PassCommand.generateInPlace(path, password.settings), PasswordSource.Generated, secret)
            } else {
                SavePlan(PassCommand.insert(path, multiline = true, force = true), PasswordSource.Given, secret)
            }
        }

    val changed: Boolean get() = secretChanged || notesChanged
    val hasOtp: Boolean get() = source.text.hasOtp

    fun updatePassword(password: String) = updatePasswordDraft { it.type(password) }

    fun regeneratePassword(random: Random) = updatePasswordDraft { it.regenerate(random) }

    fun updateGenerator(
        settings: GeneratorSettings,
        random: Random,
    ) = updatePasswordDraft { it.withSettings(settings, random) }

    fun updateCardNumber(number: String): EntryEditorState =
        if (secretDraft is SecretDraft.CardNumber) {
            copy(
                secretDraft = SecretDraft.CardNumber(cardNumberDigits(number)),
                error = null,
            )
        } else {
            this
        }

    fun updateNotes(notes: String) = copy(notes = notes, error = null)

    fun validationError(): String? =
        if (plan.secret.isEmpty() && originalSecret.isNotEmpty()) "${type.secretLabel} cannot be empty" else null

    private fun updatePasswordDraft(update: (PasswordDraft) -> PasswordDraft): EntryEditorState {
        val password = secretDraft as? SecretDraft.Password ?: return this
        return copy(secretDraft = SecretDraft.Password(update(password.draft)), error = null)
    }

    override fun toString(): String = "EntryEditorState"

    companion object {
        fun from(source: DecryptedEntry): EntryEditorState {
            val text = source.text
            val secret =
                if (source.entry.type == EntryType.Card) {
                    SecretDraft.CardNumber(text.card.number)
                } else {
                    SecretDraft.Password(PasswordDraft(text.login.password))
                }
            return EntryEditorState(source.entry.path.removeSuffix(".gpg"), source, secret, text.notes)
        }
    }
}
