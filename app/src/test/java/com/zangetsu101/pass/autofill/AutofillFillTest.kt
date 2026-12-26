// SPDX-License-Identifier: GPL-3.0-or-later
package com.zangetsu101.pass.autofill

import android.content.Context
import android.view.View
import androidx.test.core.app.ApplicationProvider
import com.zangetsu101.pass.decryption.DecryptedEntry
import com.zangetsu101.pass.passstore.EntryText
import com.zangetsu101.pass.passstore.PassEntry
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30, 35])
class AutofillFillTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()

    private fun nextId() = View(context).autofillId

    private val usernameId = nextId()
    private val passwordId = nextId()
    private val numberId = nextId()
    private val cvvId = nextId()
    private val monthId = nextId()
    private val yearId = nextId()
    private val dateId = nextId()
    private val nameId = nextId()

    private fun cardFields(
        yearDigits: Int? = null,
        dateDigits: Int? = null,
    ) = CardFormFields(numberId, cvvId, monthId, yearId, dateId, nameId, yearDigits, dateDigits)

    private fun fillText(
        form: AutofillForm,
        plaintext: String,
        fileUsername: String = "alice",
        epochSeconds: Long = 0L,
    ): List<Pair<android.view.autofill.AutofillId, String>> {
        val outcome = resolveFill(form, decrypted(plaintext, fileUsername), epochSeconds) as FillOutcome.Values
        return outcome.fields.map { (id, value) -> id to value.textValue.toString() }
    }

    @Test
    fun `login fill writes the username line and not the file name`() {
        val form = AutofillForm.Login(usernameId, passwordId)
        assertEquals(
            listOf(usernameId to "dave", passwordId to "s3cr3t"),
            fillText(form, "s3cr3t\nurl: https://github.com\nlogin: dave", fileUsername = "github.com"),
        )
    }

    @Test
    fun `login fill skips a field that the form does not have`() {
        val form = AutofillForm.Login(usernameId = null, passwordId = passwordId)
        assertEquals(listOf(passwordId to "s3cr3t"), fillText(form, "s3cr3t"))
    }

    @Test
    fun `login fill writes the file name when the entry has no username line`() {
        val form = AutofillForm.Login(usernameId = usernameId, passwordId = null)
        assertEquals(listOf(usernameId to "alice"), fillText(form, "s3cr3t\n", fileUsername = "alice"))
    }

    @Test
    fun `login fill rejects an OTP-only entry with no password`() {
        val form = AutofillForm.Login(usernameId, passwordId)
        assertEquals(
            FillOutcome.Empty(FillEmptyReason.MissingSecret),
            resolveFill(form, decrypted(TOTP_LINE), epochSeconds = 0L),
        )
    }

    @Test
    fun `login fill returns no matching fields when neither username nor password field is present`() {
        val form = AutofillForm.Login(usernameId = null, passwordId = null, otp = OtpFormFields(listOf(nextId())))
        assertEquals(
            FillOutcome.Empty(FillEmptyReason.NoMatchingFields),
            resolveFill(form, decrypted("s3cr3t\n$RFC_TOTP_LINE\n"), epochSeconds = 59L),
        )
    }

    @Test
    fun `combined login and OTP form fills credentials and TOTP when present`() {
        val otpId = nextId()
        val form = AutofillForm.Login(usernameId, passwordId, OtpFormFields(listOf(otpId)))

        assertEquals(
            listOf(usernameId to "alice", passwordId to "s3cr3t", otpId to "287082"),
            fillText(form, "s3cr3t\n$RFC_TOTP_LINE\n", epochSeconds = 59L),
        )
    }

    @Test
    fun `combined login and OTP form still fills login when the entry has no OTP`() {
        val otpId = nextId()
        val form = AutofillForm.Login(usernameId, passwordId, OtpFormFields(listOf(otpId)))

        assertEquals(
            listOf(usernameId to "alice", passwordId to "s3cr3t"),
            fillText(form, "s3cr3t\n", epochSeconds = 0L),
        )
    }

    @Test
    fun `card fill writes each field from the Note Fields`() {
        val form = AutofillForm.Card(cardFields(yearDigits = 2, dateDigits = 4))
        assertEquals(
            listOf(
                numberId to "4111111111111111",
                cvvId to "123",
                monthId to "03",
                yearId to "27",
                dateId to "03/2027",
                nameId to "J Doe",
            ),
            fillText(form, "4111111111111111\ncvv: 123\nexpiry: 3/27\ncardholder: J Doe\n"),
        )
    }

    @Test
    fun `card fill writes the digits of a number with spaces and the first cvv`() {
        val form = AutofillForm.Card(cardFields())
        assertEquals(
            listOf(numberId to "4532015112830366", cvvId to "111"),
            fillText(form, "4532 0151 1283 0366\ncvv: 111\ncvv: 222\n"),
        )
    }

    @Test
    fun `card fill skips a cvv without a space and a key with a space`() {
        val form = AutofillForm.Card(cardFields())
        assertEquals(
            listOf(numberId to "4111111111111111"),
            fillText(form, "4111111111111111\ncvv:123\nCard Holder: J Doe\n"),
        )
    }

    @Test
    fun `card fill skips a field that the form does not have`() {
        val form = AutofillForm.Card(cardFields().copy(cvvId = null, expiryDateId = null))
        assertEquals(
            listOf(numberId to "4111111111111111", monthId to "03", yearId to "2027", nameId to "J Doe"),
            fillText(form, "4111111111111111\ncvv: 123\nexpiry: 03/27\ncardholder: J Doe\n"),
        )
    }

    @Test
    fun `card fill keeps the expiry as written when the date field has no known length`() {
        val form = AutofillForm.Card(cardFields())
        assertEquals(
            listOf(numberId to "4111", monthId to "03", yearId to "2027", dateId to "3/27"),
            fillText(form, "4111\nexpiry: 3/27\n"),
        )
        assertEquals(listOf(numberId to "4111", dateId to "soon"), fillText(form, "4111\nexpiry: soon\n"))
    }

    @Test
    fun `card fill returns empty when the entry has no matching card values or no line-1 secret`() {
        val cvvOnly = AutofillForm.Card(CardFormFields(null, cvvId, null, null, null, null, null, null))
        assertEquals(
            FillOutcome.Empty(FillEmptyReason.NoMatchingFields),
            resolveFill(cvvOnly, decrypted("4111111111111111\n"), epochSeconds = 0L),
        )
        assertEquals(
            FillOutcome.Empty(FillEmptyReason.MissingSecret),
            resolveFill(AutofillForm.Card(cardFields()), decrypted("$TOTP_LINE\ncvv: 123\n"), epochSeconds = 0L),
        )
    }

    @Test
    fun `single-box OTP fill writes the current TOTP code for Password + OTP and OTP-only entries`() {
        val otpId = nextId()
        val form = AutofillForm.Otp(OtpFormFields(listOf(otpId)))

        assertEquals(listOf(otpId to "287082"), fillText(form, "s3cr3t\n$RFC_TOTP_LINE\n", epochSeconds = 59L))
        assertEquals(listOf(otpId to "287082"), fillText(form, "$RFC_TOTP_LINE\n", epochSeconds = 59L))
    }

    @Test
    fun `split-digit OTP fill writes one digit into each box in order`() {
        val boxes = List(6) { nextId() }
        val form = AutofillForm.Otp(OtpFormFields(boxes))

        assertEquals(
            listOf(
                boxes[0] to "2",
                boxes[1] to "8",
                boxes[2] to "7",
                boxes[3] to "0",
                boxes[4] to "8",
                boxes[5] to "2",
            ),
            fillText(form, "$RFC_TOTP_LINE\n", epochSeconds = 59L),
        )
    }

    @Test
    fun `OTP fill reports missing, HOTP, invalid, and mismatched-length codes`() {
        val singleBox = AutofillForm.Otp(OtpFormFields(listOf(nextId())))

        assertEquals(
            FillOutcome.Empty(FillEmptyReason.MissingOtp),
            resolveFill(singleBox, decrypted("s3cr3t\n"), epochSeconds = 0L),
        )
        assertEquals(
            FillOutcome.Empty(FillEmptyReason.HotpNotSupported),
            resolveFill(singleBox, decrypted("otpauth://hotp/Acme:alice?secret=JBSWY3DPEHPK3PXP&counter=0\n"), epochSeconds = 0L),
        )
        assertEquals(
            FillOutcome.Empty(FillEmptyReason.InvalidOtp),
            resolveFill(singleBox, decrypted("otpauth://totp/Acme:alice?secret=INVALID0\n"), epochSeconds = 0L),
        )

        val eightDigitLine = "otpauth://totp/Acme:alice?secret=GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ&digits=8"
        val sixBoxes = AutofillForm.Otp(OtpFormFields(List(6) { nextId() }))
        assertEquals(
            FillOutcome.Empty(FillEmptyReason.OtpLengthMismatch),
            resolveFill(sixBoxes, decrypted("$eightDigitLine\n"), epochSeconds = 59L),
        )
    }

    private fun decrypted(
        plaintext: String,
        fileUsername: String = "alice",
    ) = DecryptedEntry(
        PassEntry("web/$fileUsername.gpg", "web", fileUsername, File("web/$fileUsername.gpg")),
        EntryText.read(plaintext),
        byteArrayOf(),
    )

    private companion object {
        const val TOTP_LINE = "otpauth://totp/Acme:alice?secret=JBSWY3DPEHPK3PXP"
        const val RFC_TOTP_LINE = "otpauth://totp/test?secret=GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ"
    }
}
