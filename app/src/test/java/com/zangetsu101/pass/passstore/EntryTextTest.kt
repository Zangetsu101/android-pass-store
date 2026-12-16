// SPDX-License-Identifier: GPL-3.0-or-later
package com.zangetsu101.pass.passstore

import com.zangetsu101.pass.otp.Otp
import com.zangetsu101.pass.otp.OtpProblem
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.MethodSource
import org.junit.jupiter.params.provider.ValueSource

class EntryTextTest {
    private val uri = "otpauth://totp/First:alice?secret=GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ"
    private val second = "otpauth://totp/Second:alice?secret=GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ"

    private fun EntryText.otpLabel() = (otp as Otp.Totp).label.name

    @Test
    fun `line 1 is the secret and the other lines are the notes`() {
        val text = EntryText.read("password\nusername: bob\n")
        assertEquals("password", text.secret)
        assertEquals("username: bob", text.notes)
        assertNull(text.otp)
        assertFalse(text.hasOtp)
    }

    @Test
    fun `indented OTP Lines are found and removed, and the first one wins`() {
        val otpOnly = EntryText.read(" \t $uri\nnotes: retained\n\t$second")
        assertEquals("", otpOnly.secret)
        assertEquals("notes: retained", otpOnly.notes)
        assertEquals("First · alice", otpOnly.otpLabel())
        val withPassword = EntryText.read("password\n \t $uri\n\t$second")
        assertEquals("password", withPassword.secret)
        assertEquals("", withPassword.notes)
        assertEquals("First · alice", withPassword.otpLabel())
    }

    @Test
    fun `a Password + OTP Entry loses every OTP Line from the notes`() {
        val text = EntryText.read("password\r\n$uri\r\nurl: example.com\r\n$second\r\n")
        assertEquals("password", text.secret)
        assertEquals("url: example.com", text.notes)
        assertEquals("First · alice", text.otpLabel())
    }

    @Test
    fun `an OTP-only Entry has no secret and no notes`() {
        val text = EntryText.read("$uri\n")
        assertEquals("", text.secret)
        assertEquals("", text.notes)
        assertEquals("First · alice", text.otpLabel())
        assertTrue(text.hasOtp)
    }

    @Test
    fun `an invalid first OTP Line wins, and no note becomes the secret`() {
        val text = EntryText.read("otpauth://bad\nnotes: retained\n$uri")
        assertEquals("", text.secret)
        assertEquals("notes: retained", text.notes)
        assertEquals(Otp.Invalid(OtpProblem.Malformed), text.otp)
        assertTrue(text.hasOtp)
    }

    @Test
    fun `the notes keep blank lines and every line ending becomes a newline`() {
        val text = EntryText.read("old\r\nuser: alice\n\totpauth://totp/alice?secret=JBSWY3DPEHPK3PXP\r\n\r\nold note\r  otpauth://invalid")
        assertEquals("user: alice\n\nold note", text.notes)
    }

    @Test
    fun `an empty text has no secret, no notes and no fields`() {
        val text = EntryText.read("")
        assertEquals("", text.secret)
        assertEquals("", text.notes)
        assertEquals(emptyList<NoteField>(), text.fields)
        assertEquals(emptyList<String>(), text.lines)
    }

    @Test
    fun `key value lines become fields and the other lines keep their order`() {
        val text = EntryText.read("pw\nusername: alice\nfirst note\nurl: https://example.com/login?a=b\n\nsecond note\n\n")
        assertEquals(
            listOf(NoteField("username", "alice"), NoteField("url", "https://example.com/login?a=b")),
            text.fields,
        )
        assertEquals(listOf("first note", "", "second note"), text.lines)
    }

    @Test
    fun `lines that do not match key colon space value stay as lines`() {
        val lines =
            listOf(
                "pin : 1234",
                "two words: value",
                "Card Holder: J Doe",
                "no colon here",
                "https://example.com",
                "cvv:123",
                "empty:",
                "blank:   ",
                " indented: value",
            )
        val text = EntryText.read("pw\n" + lines.joinToString("\n"))
        assertEquals(emptyList<NoteField>(), text.fields)
        assertEquals(lines, text.lines)
    }

    @Test
    fun `OTP Lines are in neither the fields nor the lines`() {
        val text = EntryText.read("pw\nuser: bob\n  otpauth://totp/x?secret=ABC\nnote")
        assertEquals(listOf(NoteField("user", "bob")), text.fields)
        assertEquals(listOf("note"), text.lines)
    }

    @Test
    fun `the value keeps inner spaces and colons and loses outer spaces`() {
        val text = EntryText.read("pw\nanswer:\tred  car: blue \nUserName: Alice")
        assertEquals(listOf(NoteField("answer", "red  car: blue"), NoteField("UserName", "Alice")), text.fields)
    }

    @Test
    fun `the key of a line is the word before the colon with or without a value`() {
        assertEquals("username", noteKey("username: "))
        assertEquals("Url", noteKey("Url:https://example.com"))
        assertEquals(null, noteKey("two words: value"))
        assertEquals(null, noteKey(" indented: value"))
        assertEquals(null, noteKey("no colon here"))
    }

    @Test
    fun `secret keys are pin cvv secret answer recovery and each key with password`() {
        val secret = listOf("pin", "cvv", "secret", "answer", "recovery", "password", "wifi-password", "PasswordHint", "PIN")
        val plain = listOf("username", "url", "email", "pins", "pass", "recovery-email", "cardholder")
        assertEquals(secret, secret.filter { NoteField(it, "x").secret })
        assertEquals(emptyList<String>(), plain.filter { NoteField(it, "x").secret })
    }

    @Test
    fun `the text of a Note Field leaves out the value`() {
        assertEquals("NoteField(pin)", NoteField("pin", "1234").toString())
    }

    @Test
    fun `the line count of the notes skips blank lines`() {
        assertEquals(0, noteLineCount(""))
        assertEquals(0, noteLineCount("\n  \n"))
        assertEquals(2, noteLineCount("username: alice\n\nnote\n"))
    }

    @Test
    fun `the Username Line comes from username then login then user`() {
        assertEquals("u1", EntryText.read("pw\nuser: u3\nlogin: u2\nusername: u1").login.username)
        assertEquals("u2", EntryText.read("pw\nuser: u3\nlogin: u2").login.username)
        assertEquals("u3", EntryText.read("pw\nemail: e@x.com\nuser: u3").login.username)
        assertNull(EntryText.read("pw\nemail: e@x.com\nnote").login.username)
    }

    @Test
    fun `the first Username Line wins and the key ignores case`() {
        assertEquals("first", EntryText.read("pw\nUsername: first\nusername: second").login.username)
    }

    @Test
    fun `a username line that is not a Note Field does not count`() {
        assertNull(EntryText.read("pw\nusername :bob\nusername:").login.username)
    }

    @Test
    fun `the password is line 1`() {
        assertEquals("s3cr3t", EntryText.read("s3cr3t\nlogin: dave").login.password)
        assertEquals("", EntryText.read("$uri\n").login.password)
    }

    @Test
    fun `card fields come from Note Fields and the first field with a key wins`() {
        val card = EntryText.read("4111111111111111\nCVV: 111\ncvv: 222\ncardholder: J Doe\nexpiry: 03/27\n").card
        assertEquals("111", card.cvv)
        assertEquals("J Doe", card.cardholder)
        assertEquals("03/27", card.expiry)
        assertEquals(CardExpiry("03", "2027"), card.expiryDate)
    }

    @Test
    fun `a cvv without a space and a key with a space are not card fields`() {
        val card = EntryText.read("4111111111111111\ncvv:123\nCard Holder: J Doe").card
        assertNull(card.cvv)
        assertNull(card.cardholder)
    }

    @Test
    fun `a card number written with spaces or dashes gives its digits`() {
        val spaces = EntryText.read("4532 0151 1283 0366\n").card
        assertEquals("4532015112830366", spaces.number)
        assertEquals("4532 0151 1283 0366", spaces.grouped)
        val dashes = EntryText.read("3782-822463-10005").card
        assertEquals("378282246310005", dashes.number)
        assertEquals("3782 822463 10005", dashes.grouped)
    }

    @Test
    fun `a card number of digits shows in groups`() {
        val card = EntryText.read("4111111111111111\n").card
        assertEquals("4111111111111111", card.number)
        assertEquals("4111 1111 1111 1111", card.grouped)
    }

    @Test
    fun `line 1 with other text is the number as written and has no groups`() {
        val card = EntryText.read("see the notes\n").card
        assertEquals("see the notes", card.number)
        assertNull(card.grouped)
        assertNull(EntryText.read("").card.grouped)
        assertNull(EntryText.read("- -").card.grouped)
        assertEquals("٣٣٣ ٣٣٣", EntryText.read("٣٣٣ ٣٣٣").card.number)
        assertNull(EntryText.read("٣٣٣ ٣٣٣").card.grouped)
    }

    @Test
    fun `the expiry date reads month and year in short and long forms`() {
        fun expiryDate(raw: String) = EntryText.read("4111\nexpiry: $raw").card.expiryDate
        assertEquals(CardExpiry("12", "2027"), expiryDate("12/27"))
        assertEquals(CardExpiry("12", "2027"), expiryDate("12/2027"))
        assertEquals(CardExpiry("03", "2027"), expiryDate("3/27"))
        assertEquals(CardExpiry("01", "2027"), expiryDate("01/27"))
        assertEquals(CardExpiry("03", "2027"), expiryDate("03 - 2027 "))
    }

    @ParameterizedTest
    @ValueSource(strings = ["1227", "13/27", "00/27", "12/123", "ab/cd"])
    fun `an expiry that is not a date has the raw value and no date`(raw: String) {
        val card = EntryText.read("4111\nexpiry: $raw").card
        assertEquals(raw, card.expiry)
        assertNull(card.expiryDate)
    }

    @Test
    fun `the expiry formats the year and the date for the field length`() {
        val expiry = CardExpiry("03", "2027")
        assertEquals("27", expiry.yearText(2))
        assertEquals("2027", expiry.yearText(4))
        assertEquals("2027", expiry.yearText(null))
        assertEquals("03/27", expiry.dateText(2))
        assertEquals("03/2027", expiry.dateText(4))
    }

    @Test
    fun `editing keeps valid and invalid OTP Lines and mixed endings`() {
        val text = EntryText.read("old\r\nuser: alice\n\totpauth://totp/alice?secret=JBSWY3DPEHPK3PXP\r\nold note\r  otpauth://invalid")
        assertEquals(
            "new\r\nuser: alice\n\totpauth://totp/alice?secret=JBSWY3DPEHPK3PXP\r\nnew note  \r  otpauth://invalid",
            text.login.edit("new", "user: alice\nnew note  "),
        )
    }

    @Test
    fun `a new password replaces only line 1 and keeps the rest of the file`() {
        val original = "old\r\nuser: alice\n\totpauth://totp/alice?secret=JBSWY3DPEHPK3PXP\r\n\r\nnote\r\n"
        val text = EntryText.read(original)
        assertEquals(
            "zj5-EpD9[kZuZgQK,2lhRD,5A\r\nuser: alice\n\totpauth://totp/alice?secret=JBSWY3DPEHPK3PXP\r\n\r\nnote\r\n",
            text.login.edit("zj5-EpD9[kZuZgQK,2lhRD,5A", text.notes),
        )
    }

    @Test
    fun `editing an OTP-only Entry keeps its first line and final newline`() {
        val text = EntryText.read("otpauth://invalid\r\n")
        assertEquals("otpauth://invalid\r\nnote\r\n", text.login.edit("", "note"))
        assertEquals("new\r\notpauth://invalid\r\n", text.login.edit("new", ""))
    }

    @Test
    fun `OTP Lines stay between surviving notes when earlier notes are inserted or deleted`() {
        val text = EntryText.read("password\r\nA\r\nobsolete\r\notpauth://invalid\r\nB")
        assertEquals("password\r\nnew\r\nA\r\notpauth://invalid\r\nB", text.login.edit("password", "new\nA\nB"))
    }

    @Test
    fun `clearing every note leaves line 1 and the final newline`() {
        assertEquals("pw\n", EntryText.read("pw\nnote\n").login.edit("pw", ""))
    }

    @Test
    fun `the text of an Entry Text and its views leaves out the secret`() {
        val text = EntryText.read("s3cr3t\ncvv: 123\n")
        assertEquals(listOf("EntryText", "LoginDetails", "CardDetails"), listOf(text, text.login, text.card).map { it.toString() })
    }

    @Test
    fun `saving notes keeps blank lines and an unterminated final line`() {
        val text = EntryText.read("password\nnotes")
        assertEquals("password\n\nnew\n  ", text.login.edit("password", "\nnew\n  "))
    }

    @Test
    fun `a card number keeps its spaces when only the notes change`() {
        val card = EntryText.read("4111 1111 1111 1111\n").card
        assertEquals("4111 1111 1111 1111\ncvv: 123\n", card.edit(card.number, "cvv: 123"))
    }

    @Test
    fun `a changed card number saves as digits`() {
        val card = EntryText.read("4111 1111 1111 1111\ncvv: 123\n").card
        assertEquals("4242424242424242\ncvv: 123\n", card.edit("4242424242424242", "cvv: 123"))
    }

    @Test
    fun `a card with text on line 1 keeps the text when only the notes change`() {
        val card = EntryText.read("see the notes\n").card
        assertEquals("see the notes\ncvv: 123\n", card.edit(card.number, "cvv: 123"))
    }

    @Test
    fun `a new entry ends with one newline`() {
        assertEquals("pw\n", EntryText.create("pw", ""))
        assertEquals("pw\nuser: alice\n", EntryText.create("pw", "user: alice"))
        assertEquals("4111111111111111\ncvv: 123\n\nnote\n", EntryText.create("4111111111111111", "cvv: 123\n\nnote\n\n  \n"))
    }

    @Test
    fun `a new entry reads back with the same secret and notes`() {
        val text = EntryText.read(EntryText.create("pw", "user: alice\nnote"))
        assertEquals("pw", text.secret)
        assertEquals("user: alice\nnote", text.notes)
    }

    @Test
    fun `a new OTP Line goes after the last line with the endings of the file`() {
        val link = "otpauth://totp/GitHub:alice?secret=JBSWY3DPEHPK3PXP"
        assertEquals("pw\nuser: alice\n$link\n", EntryText.read("pw\nuser: alice\n").withOtp(link))
        assertEquals("pw\r\nnote\r\n$link\r\n", EntryText.read("pw\r\nnote\r\n").withOtp(link))
        assertEquals("pw\n$link", EntryText.read("pw").withOtp(link))
    }

    @Test
    fun `a new OTP Line replaces only the first OTP Line and keeps every other line`() {
        val link = "otpauth://totp/GitLab:alice?secret=JBSWY3DPEHPK3PXP"
        val original = "pw\r\n  otpauth://totp/old?secret=MY\r\nnote\notpauth://second\n"
        assertEquals("pw\r\n$link\r\nnote\notpauth://second\n", EntryText.read(original).withOtp(link))
        assertEquals("$link\n", EntryText.read("otpauth://totp/old?secret=MY\n").withOtp(link))
    }

    @Test
    fun `a new OTP-only Entry is the link and a newline`() {
        val link = "otpauth://totp/GitLab:alice?secret=JBSWY3DPEHPK3PXP"
        assertEquals("$link\n", EntryText.createOtpOnly(link))
        assertEquals("GitLab · alice", EntryText.read(EntryText.createOtpOnly(link)).otpLabel())
    }

    @ParameterizedTest
    @MethodSource("fixtures")
    fun `an edit with the values that were read gives the same text`(plaintext: String) {
        val text = EntryText.read(plaintext)
        assertEquals(plaintext, text.login.edit(text.login.password, text.notes))
        assertEquals(plaintext, text.card.edit(text.card.number, text.notes))
    }

    companion object {
        @JvmStatic
        fun fixtures() =
            listOf(
                "pw\r\nuser: alice\r\nnote\r\n",
                "pw\rnote\r",
                "pw\nuser: alice",
                "otpauth://totp/test?secret=JBSWY3DPEHPK3PXP\n",
                "pw\nA\notpauth://totp/test?secret=JBSWY3DPEHPK3PXP\nB\n",
                "pw\notpauth://bad\nnote\n",
                "4532 0151 1283 0366\ncvv: 123\n",
                "see the notes\ncvv: 123\n",
                "4111111111111111\ncvv:123\n",
                "4111111111111111\ncvv: 111\ncvv: 222\n",
                "pw\nhttps://example.com/login\n",
                "pw\nusername: alice\n",
                "pw\nlogin: alice\n",
                "pw\nuser: alice\n",
                "pw\n\n\nnote\n\n",
                "",
            )
    }
}
