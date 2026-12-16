// SPDX-License-Identifier: GPL-3.0-or-later
package com.zangetsu101.pass.passstore

import com.zangetsu101.pass.otp.Otp
import com.zangetsu101.pass.otp.parseOtp
import org.eclipse.jgit.diff.Edit
import org.eclipse.jgit.diff.HistogramDiff
import org.eclipse.jgit.diff.RawText
import org.eclipse.jgit.diff.RawTextComparator

/**
 * The Entry Text of one entry: line 1, the notes and any OTP Lines.
 * The type of an entry comes from its path, so the caller picks [login] or [card].
 *
 * These secrets are not scrubbed from memory. The plaintext exists as immutable Strings upstream,
 * so a wipe here gives no protection (threat C in docs/adr/0002-threat-model.md).
 */
class EntryText private constructor(
    private val textLines: List<TextLine>,
) {
    private class TextLine(
        val text: String,
        val ending: String,
    )

    private val firstIsOtp = textLines.firstOrNull()?.let { isOtpLine(it.text) } == true
    private val defaultEnding = textLines.firstOrNull { it.ending.isNotEmpty() }?.ending ?: "\n"
    private val finalEnding = textLines.lastOrNull()?.ending.orEmpty()
    private val noteLines = textLines.drop(1).filterNot { isOtpLine(it.text) }

    /** Line 1. It is empty for an OTP-only Entry. */
    val secret: String = if (firstIsOtp) "" else textLines.firstOrNull()?.text.orEmpty()

    /** The first OTP Line. */
    val otp: Otp? by lazy { textLines.firstOrNull { isOtpLine(it.text) }?.let { parseOtp(it.text) } }

    /** True when the text has an OTP Line, also when the line is not valid. */
    val hasOtp: Boolean = textLines.any { isOtpLine(it.text) }

    /** The notes as the editor shows them: each line after line 1 that is not an OTP Line. */
    val notes: String = noteLines.joinToString("\n") { it.text }

    /** The Note Fields, in the order of the notes. */
    val fields: List<NoteField> by lazy { noteLines.mapNotNull { noteField(it.text) } }

    /** The note lines that are not Note Fields, without the blank lines at the end. */
    val lines: List<String> by lazy {
        noteLines.map { it.text }.filter { noteField(it) == null }.dropLastWhile { it.isBlank() }
    }

    val login: LoginDetails by lazy { LoginDetails(this) }

    val card: CardDetails by lazy { CardDetails(this) }

    /** The value of the first Note Field with [key]. The key ignores case. */
    internal fun field(key: String): String? = fields.firstOrNull { it.key.equals(key, ignoreCase = true) }?.value

    /** Writes [link] into the text as `pass otp append` does: it replaces the first OTP Line, or adds a line at the end. */
    fun withOtp(link: String): String {
        val index = textLines.indexOfFirst { isOtpLine(it.text) }
        val result =
            if (index >= 0) {
                textLines.toMutableList().also { it[index] = TextLine(link, it[index].ending) }
            } else {
                textLines + TextLine(link, "")
            }
        return join(result)
    }

    /**
     * Applies the Round-trip rule: the text changes only where [secret] and [notes] change.
     * Hidden lines, OTP Lines in their positions, line endings and the final newline stay as they are.
     */
    internal fun edit(
        secret: String,
        notes: String,
    ): String {
        val noteEdits = if (notes == this.notes) null else editNotes(notes)
        val result =
            buildList {
                if (!firstIsOtp || secret.isNotEmpty()) {
                    add(TextLine(secret, if (firstIsOtp) defaultEnding else textLines.firstOrNull()?.ending.orEmpty()))
                }
                var noteIndex = 0
                for (line in textLines.drop(if (firstIsOtp) 0 else 1)) {
                    if (isOtpLine(line.text) || noteEdits == null) {
                        add(line)
                    } else {
                        addAll(noteEdits[noteIndex++])
                    }
                }
                if (noteEdits != null) addAll(noteEdits.last())
            }
        return join(result)
    }

    private fun join(result: List<TextLine>) =
        buildString {
            result.forEachIndexed { index, line ->
                append(line.text)
                append(if (index == result.lastIndex) finalEnding else line.ending.ifEmpty { defaultEnding })
            }
        }

    private fun editNotes(notes: String): List<List<TextLine>> {
        val updated = if (notes.isEmpty()) emptyList() else notes.lines()

        fun asRawText(lines: List<String>): RawText {
            val text = if (lines.isEmpty()) "" else lines.joinToString("\n", postfix = "\n")
            return RawText(text.toByteArray(Charsets.UTF_8))
        }
        val edits =
            HistogramDiff().diff(
                RawTextComparator.DEFAULT,
                asRawText(noteLines.map { it.text }),
                asRawText(updated),
            )

        return assignToNoteSlots(edits, updated)
    }

    /**
     * Puts each line of [updated] in the slot of an original note line. Insertions next to
     * surviving notes follow those anchors, so an OTP Line keeps its position between them.
     */
    private fun assignToNoteSlots(
        edits: List<Edit>,
        updated: List<String>,
    ): List<List<TextLine>> {
        val slots = List(noteLines.size + 1) { mutableListOf<TextLine>() }
        var unchangedFrom = 0
        for (edit in edits) {
            for (index in unchangedFrom until edit.beginA) slots[index].add(noteLines[index])
            for (index in edit.beginB until edit.endB) {
                val slot = if (edit.lengthA == 0) edit.beginA else minOf(edit.beginA + index - edit.beginB, edit.endA - 1)
                val ending = if (edit.lengthA > index - edit.beginB) noteLines[slot].ending else defaultEnding
                slots[slot].add(TextLine(updated[index], ending))
            }
            unchangedFrom = edit.endA
        }
        for (index in unchangedFrom until noteLines.size) slots[index].add(noteLines[index])
        return slots
    }

    override fun toString() = "EntryText"

    companion object {
        private val linePattern = Regex("([^\\r\\n]*)(\\r\\n|\\r|\\n|$)")

        fun read(plaintext: String): EntryText =
            EntryText(
                linePattern
                    .findAll(plaintext)
                    .filter { it.value.isNotEmpty() }
                    .map { TextLine(it.groupValues[1], it.groupValues[2]) }
                    .toList(),
            )

        /** The text of a new login or Card Entry. It drops the blank lines at the end of [notes] and ends with one newline. */
        fun create(
            secret: String,
            notes: String,
        ): String {
            val noteText = notes.lines().dropLastWhile { it.isBlank() }.joinToString("\n")
            return if (noteText.isEmpty()) "$secret\n" else "$secret\n$noteText\n"
        }

        /** The text of a new OTP-only Entry. */
        fun createOtpOnly(link: String): String = "$link\n"
    }
}

/** The view of an [EntryText] for a login entry. */
class LoginDetails internal constructor(
    private val text: EntryText,
) {
    val password: String get() = text.secret

    /** The value of the Username Line: the first Note Field with the key `username`, `login` or `user`, in that order of keys. */
    val username: String? = usernameKeys.firstNotNullOfOrNull(text::field)

    /** The new text with [password] on line 1 and the [notes] that the editor gives. */
    fun edit(
        password: String,
        notes: String,
    ): String = text.edit(password, notes)

    override fun toString() = "LoginDetails"
}

/** The view of an [EntryText] for a Card Entry. */
class CardDetails internal constructor(
    private val text: EntryText,
) {
    private val writtenNumber =
        text.secret.takeIf { line ->
            line.any(Char::isCardDigit) &&
                line.all { it.isCardDigit() || it == ' ' || it == '-' }
        }

    /** The digits of line 1 when line 1 is a number written with spaces or dashes. Otherwise line 1 as written. */
    val number: String = writtenNumber?.filter(Char::isCardDigit) ?: text.secret

    /** The number in groups for display, or null when line 1 is not a number. */
    val grouped: String? get() = writtenNumber?.let { groupCardNumber(number) }

    val cvv: String? get() = text.field("cvv")

    val cardholder: String? get() = text.field("cardholder")

    /** The `expiry` Note Field as written. */
    val expiry: String? get() = text.field("expiry")

    val expiryDate: CardExpiry? get() = expiry?.let(::parseCardExpiry)

    /** The new text with [number] on line 1. When [number] is the same as [CardDetails.number], line 1 stays as written. */
    fun edit(
        number: String,
        notes: String,
    ): String = text.edit(if (number == this.number) text.secret else number, notes)

    override fun toString() = "CardDetails"
}

/** A card expiry with a two-digit month and a four-digit year. */
data class CardExpiry(
    val month: String,
    val year: String,
) {
    init {
        require(month.length == 2 && year.length == 4) { "a card expiry has a two-digit month and a four-digit year" }
    }

    /** The year with 2 or 4 digits. When [digits] is null, the year has 4 digits. */
    fun yearText(digits: Int?): String = if (digits == 2) year.takeLast(2) else year

    fun dateText(digits: Int?): String = "$month/${yearText(digits)}"
}

/** A Note Field: a `key: value` line from the notes of an entry. */
data class NoteField(
    val key: String,
    val value: String,
) {
    /** A Secret Note Field has a key that names a secret, such as `pin` or `wifi-password`. */
    val secret: Boolean
        get() = key.lowercase().let { it in secretKeys || "password" in it }

    override fun toString(): String = "NoteField($key)"
}

/** The key of [line], also when the line has no value yet. A Note Field uses the same rule for its key. */
fun noteKey(line: String): String? = keyPattern.find(line)?.groupValues?.get(1)

/** The number of notes lines that are not blank. */
fun noteLineCount(notes: String): Int = notes.lines().count { it.isNotBlank() }

private fun isOtpLine(line: String): Boolean = line.trimStart(' ', '\t').startsWith("otpauth://")

private fun noteField(line: String): NoteField? = fieldPattern.matchEntire(line)?.let { NoteField(it.groupValues[1], it.groupValues[2]) }

private val expiryPattern = Regex("""(\d{1,2})\s*[/-]\s*(\d{2}|\d{4})""")

/** Reads the `expiry` Note Field of a Card Entry, for example `03/27` or `3/2027`. */
private fun parseCardExpiry(raw: String): CardExpiry? {
    val match = expiryPattern.matchEntire(raw.trim()) ?: return null
    val (month, year) = match.destructured
    if (month.toInt() !in 1..12) return null
    return CardExpiry(month.padStart(2, '0'), if (year.length == 2) "20$year" else year)
}

private val secretKeys = setOf("pin", "cvv", "secret", "answer", "recovery")
private val usernameKeys = listOf("username", "login", "user")

private const val KEY = """[^\s:]+"""
private val keyPattern = Regex("""^($KEY):""")
private val fieldPattern = Regex("""($KEY):\s+(.*\S)\s*""")
