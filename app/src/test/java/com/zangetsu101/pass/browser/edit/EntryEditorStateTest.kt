// SPDX-License-Identifier: GPL-3.0-or-later
package com.zangetsu101.pass.browser.edit

import com.zangetsu101.pass.browser.editor.assertPlan
import com.zangetsu101.pass.decryption.DecryptedEntry
import com.zangetsu101.pass.generator.CharacterSet
import com.zangetsu101.pass.generator.GeneratorSettings
import com.zangetsu101.pass.generator.PasswordDraft
import com.zangetsu101.pass.passstore.EntryText
import com.zangetsu101.pass.passstore.PassEntry
import com.zangetsu101.pass.passstore.PasswordSource
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File

class EntryEditorStateTest {
    @Test
    fun `a Generated Password with the same notes replaces only line 1`() {
        val settings = GeneratorSettings().withLength(32).toggle(CharacterSet.Symbols)
        val editor = editor("old\nuser: alice", SecretDraft.Password(PasswordDraft("new", settings, generated = true)))
        assertPlan(editor.plan, "pass generate -i -n dev/github.com 32", PasswordSource.Generated, "new")
    }

    @Test
    fun `a Generated Password with changed notes uses the Given Password source`() {
        val editor = editor("old\nuser: alice", SecretDraft.Password(PasswordDraft("new", generated = true)))
        assertPlan(editor.copy(notes = "user: bob").plan, "pass insert -m -f dev/github.com", PasswordSource.Given, "new")
    }

    @Test
    fun `the same password and notes do not use in-place generation`() {
        val editor = editor("same\nuser: alice", SecretDraft.Password(PasswordDraft("same", generated = true)))
        assertPlan(editor.plan, "pass insert -m -f dev/github.com", PasswordSource.Given, "same")
    }

    @Test
    fun `a Given Password uses multiline insert`() {
        val editor = editor("old", SecretDraft.Password(PasswordDraft("typed")))
        assertPlan(editor.plan, "pass insert -m -f dev/github.com", PasswordSource.Given, "typed")
    }

    @Test
    fun `the editor of a card with text on line 1 starts from that text and has no change`() {
        val editor = EntryEditorState.from(decrypted("see the notes\n", "cards/visa", isCard = true))
        assertEquals(SecretDraft.CardNumber("see the notes"), editor.secretDraft)
        assertFalse(editor.changed)
    }

    @Test
    fun `editing notes on an OTP-only Entry keeps the secret empty`() {
        val editor = editor("otpauth://totp/test?secret=JBSWY3DPEHPK3PXP", SecretDraft.Password(PasswordDraft("")))
        assertPlan(editor.copy(notes = "user: alice").plan, "pass insert -m -f dev/github.com", PasswordSource.Given, "")
    }

    private fun editor(
        plaintext: String,
        secret: SecretDraft,
        path: String = "dev/github.com",
    ): EntryEditorState {
        val source = decrypted(plaintext, path)
        return EntryEditorState(path, source, secret, source.text.notes)
    }

    private fun decrypted(
        plaintext: String,
        path: String,
        isCard: Boolean = false,
    ) = DecryptedEntry(PassEntry("$path.gpg", null, path, File("$path.gpg"), isCard), EntryText.read(plaintext), byteArrayOf())
}
