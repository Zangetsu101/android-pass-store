// SPDX-License-Identifier: GPL-3.0-or-later
package com.zangetsu101.pass.passstore

import io.kotest.property.Arb
import io.kotest.property.arbitrary.Codepoint
import io.kotest.property.arbitrary.bind
import io.kotest.property.arbitrary.boolean
import io.kotest.property.arbitrary.choice
import io.kotest.property.arbitrary.filter
import io.kotest.property.arbitrary.filterNot
import io.kotest.property.arbitrary.list
import io.kotest.property.arbitrary.map
import io.kotest.property.arbitrary.of
import io.kotest.property.arbitrary.orNull
import io.kotest.property.arbitrary.string
import io.kotest.property.checkAll
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

private const val CASES = 200

class EntryTextPropertyTest {
    @Test
    fun `an edit with the values that were read gives the same text`() =
        runTest {
            checkAll(CASES, entryTexts) { plaintext ->
                val text = EntryText.read(plaintext)

                assertEquals(plaintext, text.login.edit(text.login.password, text.notes))
                assertEquals(plaintext, text.card.edit(text.card.number, text.notes))
            }
        }

    @Test
    fun `a new read after a login edit gives the new password and notes`() =
        runTest {
            checkAll(CASES, edits(secrets).filterNot(::mayLoseBlankLine)) { (plaintext, password, notes) ->
                val edited = EntryText.read(EntryText.read(plaintext).login.edit(password, notes))

                assertEquals(password to notes, edited.login.password to edited.notes)
            }
        }

    @Test
    fun `a new read after a card edit gives the new number and notes`() =
        runTest {
            checkAll(CASES, edits(cardNumbers).filterNot(::mayLoseBlankLine)) { (plaintext, number, notes) ->
                val edited = EntryText.read(EntryText.read(plaintext).card.edit(number, notes))

                assertEquals(number to notes, edited.card.number to edited.notes)
            }
        }

    @Test
    fun `an edit keeps every OTP Line unchanged and in the same order`() =
        runTest {
            checkAll(CASES, edits(secrets)) { (plaintext, secret, notes) ->
                val text = EntryText.read(plaintext)

                assertEquals(otpLinesOf(plaintext), otpLinesOf(text.login.edit(secret, notes)))
                assertEquals(otpLinesOf(plaintext), otpLinesOf(text.card.edit(secret, notes)))
            }
        }

    @Test
    fun `an OTP Link replaces the first OTP Line and keeps all other lines`() =
        runTest {
            checkAll(CASES, entryTexts.filter { otpLinesOf(it).isNotEmpty() }, links) { plaintext, link ->
                val updated = EntryText.read(plaintext).withOtp(link)

                assertEquals(link, otpLinesOf(updated).first())
                assertEquals(plaintext, updated.replaceFirst(link, otpLinesOf(plaintext).first()))
            }
        }

    @Test
    fun `an OTP Link goes after all lines of a text with no OTP Line`() =
        runTest {
            checkAll(CASES, entryTexts.filter { otpLinesOf(it).isEmpty() }, links) { plaintext, link ->
                val updated = EntryText.read(plaintext).withOtp(link)

                assertEquals(plaintext, updated.take(plaintext.length))
                assertEquals(linesOf(plaintext), linesOf(updated) - link)
                assertEquals(listOf(link), otpLinesOf(updated))
            }
        }
}

private data class EntryEdit(
    val plaintext: String,
    val secret: String,
    val notes: String,
) {
    override fun toString() = listOf(plaintext, secret, notes).joinToString(transform = ::withVisibleEndings)
}

private fun withVisibleEndings(text: String) = "\"" + text.replace("\r", "\\r").replace("\n", "\\n") + "\""

private val otpLinePattern = Regex("""^[ \t]*otpauth://.*""")

private fun linesOf(text: String): List<String> = if (text.isEmpty()) emptyList() else text.lines()

private fun otpLinesOf(text: String): List<String> = linesOf(text).filter(otpLinePattern::matches)

private val links =
    Arb.of(
        "otpauth://totp/GitHub:alice?secret=JBSWY3DPEHPK3PXP",
        "otpauth://totp/GitLab:alice?secret=GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ&period=60",
    )

private val otpLines =
    Arb.bind(
        Arb.of("", " ", "\t", " \t "),
        Arb.choice(links, Arb.of("otpauth://hotp/alice?secret=JBSWY3DPEHPK3PXP&counter=1", "otpauth://bad", "otpauth://")),
    ) { indent, link -> indent + link }

private fun strings(
    lengths: IntRange,
    characters: String,
) = Arb.string(lengths, Arb.of(characters.codePoints().toArray().map(::Codepoint)))

/**
 * This generator omits these inputs:
 * - A line with a line break, because it is two lines.
 * - An OTP Line, because the notes and the secret never show one. A typed OTP Line is hidden on the next read.
 * - Half of a surrogate pair, because UTF-8 cannot store it.
 */
private val plainLines =
    Arb.choice(
        Arb.of("", "", "  ", "note", "username: alice", "cvv: 123", "cvv:123", "4111 1111 1111 1111", "see otpauth://totp/x"),
        strings(0..6, "a1:- \té\u0085\u2028🔑"),
    )

private val secrets = plainLines

/** This generator omits a number with spaces or dashes, because the app reads it back as digits. */
private val cardNumbers =
    Arb.choice(Arb.of("", "4111111111111111", "378282246310005", "see the notes"), strings(1..8, "0123456789"))

/** This generator omits `\r`, because each line ending in the notes reads back as `\n`. */
private val newNotes = Arb.list(plainLines, 0..6).map { it.joinToString("\n") }

private val endings = Arb.of("\n", "\r\n", "\r")

private val entryTexts =
    Arb.bind(
        Arb.list(Arb.bind(Arb.choice(plainLines, plainLines, otpLines), endings, ::Pair), 0..8),
        endings.orNull(),
        Arb.boolean(),
    ) { lines, sameEnding, finalNewline ->
        val text = lines.joinToString("") { (line, ending) -> line + (sameEnding ?: ending) }
        if (finalNewline) text else text.trimEnd('\r', '\n')
    }

private fun edits(secrets: Arb<String>): Arb<EntryEdit> = Arb.bind(entryTexts, secrets, newNotes, ::EntryEdit)

// An edit can lose a blank line in two known cases. `EntryTextTest` has an example of each. Both checks also match
// some edits that lose nothing, because the exact condition must repeat the logic of the edit.
private fun mayLoseBlankLine(edit: EntryEdit): Boolean = mayLoseLastBlankLine(edit) || mayJoinCrAndLf(edit)

private fun mayLoseLastBlankLine(edit: EntryEdit): Boolean {
    val noFinalNewline = !edit.plaintext.endsWith('\n') && !edit.plaintext.endsWith('\r')
    return noFinalNewline && edit.notes.endsWith('\n')
}

/** A blank line can put a `\n` directly after a `\r`. The two read back as one `\r\n`. */
private fun mayJoinCrAndLf(edit: EntryEdit): Boolean {
    val mixesCrAndLf = Regex("""\r(?!\n)""") in edit.plaintext && Regex("""(?<!\r)\n""") in edit.plaintext
    return mixesCrAndLf && "" in linesOf(edit.notes)
}
