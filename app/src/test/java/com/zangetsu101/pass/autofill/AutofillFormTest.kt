// SPDX-License-Identifier: GPL-3.0-or-later
package com.zangetsu101.pass.autofill

import android.content.Context
import android.content.Intent
import android.text.InputType
import android.view.View
import androidx.autofill.HintConstants
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30, 35])
class AutofillFormTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()

    private fun nextId() = View(context).autofillId

    @Test
    fun `native 2FA and SMS OTP hints classify a standalone OTP form`() {
        val tfaId = nextId()
        assertEquals(
            AutofillForm.Otp(OtpFormFields(listOf(tfaId))),
            classifyForm(listOf(FormNode(tfaId, autofillHints = listOf(HintConstants.AUTOFILL_HINT_2FA_APP_OTP)))),
        )

        val smsId = nextId()
        assertEquals(
            AutofillForm.Otp(OtpFormFields(listOf(smsId))),
            classifyForm(listOf(FormNode(smsId, autofillHints = listOf(HintConstants.AUTOFILL_HINT_SMS_OTP)))),
        )
    }

    @Test
    fun `web one-time-code hints and Chrome ONE_TIME_CODE types classify an OTP form`() {
        val hintId = nextId()
        assertEquals(
            AutofillForm.Otp(OtpFormFields(listOf(hintId))),
            classifyForm(listOf(FormNode(hintId, autofillHints = listOf("section-2fa", "one-time-code")))),
        )

        val htmlAutocompleteId = nextId()
        assertEquals(
            AutofillForm.Otp(OtpFormFields(listOf(htmlAutocompleteId))),
            classifyForm(listOf(FormNode(htmlAutocompleteId, htmlAttributes = listOf("autocomplete" to "section-2fa one-time-code")))),
        )

        val chromeId = nextId()
        assertEquals(
            AutofillForm.Otp(OtpFormFields(listOf(chromeId))),
            classifyForm(listOf(FormNode(chromeId, htmlAttributes = listOf("computed-autofill-hints" to "ONE_TIME_CODE")))),
        )
    }

    @Test
    fun `a tel or phone OTP input is classified as OTP and not as a username`() {
        val webTelId = nextId()
        assertEquals(
            AutofillForm.Otp(OtpFormFields(listOf(webTelId))),
            classifyForm(
                listOf(
                    FormNode(
                        webTelId,
                        inputType = InputType.TYPE_CLASS_PHONE,
                        autofillHints = listOf("one-time-code"),
                        htmlAttributes = listOf("type" to "tel"),
                    ),
                ),
            ),
        )
    }

    @Test
    fun `tight OTP name and id heuristics classify an OTP form without matching unrelated words`() {
        val totpId = nextId()
        assertEquals(
            AutofillForm.Otp(OtpFormFields(listOf(totpId))),
            classifyForm(listOf(FormNode(totpId, htmlAttributes = listOf("type" to "text", "name" to "totp_code")))),
        )

        val camelId = nextId()
        assertEquals(
            AutofillForm.Otp(OtpFormFields(listOf(camelId))),
            classifyForm(listOf(FormNode(camelId, htmlAttributes = listOf("type" to "text", "id" to "otpCode")))),
        )

        val acronymCamelId = nextId()
        assertEquals(
            AutofillForm.Otp(OtpFormFields(listOf(acronymCamelId))),
            classifyForm(listOf(FormNode(acronymCamelId, htmlAttributes = listOf("type" to "text", "id" to "OTPCode")))),
        )

        val pairNameId = nextId()
        assertEquals(
            AutofillForm.Otp(OtpFormFields(listOf(pairNameId))),
            classifyForm(listOf(FormNode(pairNameId, htmlAttributes = listOf("type" to "text", "name" to "verification_code")))),
        )

        val pairCamelId = nextId()
        assertEquals(
            AutofillForm.Otp(OtpFormFields(listOf(pairCamelId))),
            classifyForm(listOf(FormNode(pairCamelId, htmlAttributes = listOf("type" to "text", "id" to "authCode")))),
        )

        val telOtpId = nextId()
        assertEquals(
            AutofillForm.Otp(OtpFormFields(listOf(telOtpId))),
            classifyForm(listOf(FormNode(telOtpId, htmlAttributes = listOf("type" to "tel", "name" to "otp")))),
        )

        val numberOtpId = nextId()
        assertEquals(
            AutofillForm.Otp(OtpFormFields(listOf(numberOtpId))),
            classifyForm(listOf(FormNode(numberOtpId, htmlAttributes = listOf("type" to "number", "id" to "totp")))),
        )

        val defaultTypeOtpId = nextId()
        assertEquals(
            AutofillForm.Otp(OtpFormFields(listOf(defaultTypeOtpId))),
            classifyForm(listOf(FormNode(defaultTypeOtpId, htmlAttributes = listOf("name" to "otp")))),
        )

        assertNull(
            classifyForm(listOf(FormNode(nextId(), htmlAttributes = listOf("type" to "text", "name" to "laptop")))),
        )
        assertNull(
            classifyForm(listOf(FormNode(nextId(), htmlAttributes = listOf("type" to "text", "id" to "prototype")))),
        )
    }

    @Test
    fun `positioned SMS OTP hints sort split-digit boxes by character position`() {
        val box1 = nextId()
        val box2 = nextId()
        val box3 = nextId()
        val box4 = nextId()
        val box5 = nextId()
        val box6 = nextId()

        val form =
            classifyForm(
                listOf(
                    FormNode(box3, autofillHints = listOf(HintConstants.generateSmsOtpHintForCharacterPosition(3))),
                    FormNode(box1, autofillHints = listOf(HintConstants.generateSmsOtpHintForCharacterPosition(1))),
                    FormNode(box6, autofillHints = listOf(HintConstants.generateSmsOtpHintForCharacterPosition(6))),
                    FormNode(box2, autofillHints = listOf(HintConstants.generateSmsOtpHintForCharacterPosition(2))),
                    FormNode(box5, autofillHints = listOf(HintConstants.generateSmsOtpHintForCharacterPosition(5))),
                    FormNode(box4, autofillHints = listOf(HintConstants.generateSmsOtpHintForCharacterPosition(4))),
                ),
            )

        assertEquals(AutofillForm.Otp(OtpFormFields(listOf(box1, box2, box3, box4, box5, box6))), form)
    }

    @Test
    fun `positioned SMS OTP hints deduplicate repeated positions and take precedence over unpositioned OTP nodes`() {
        val firstPos1 = nextId()
        val duplicatePos1 = nextId()
        val pos2 = nextId()
        val unpositioned = nextId()

        val form =
            classifyForm(
                listOf(
                    FormNode(unpositioned, autofillHints = listOf("one-time-code")),
                    FormNode(pos2, autofillHints = listOf(HintConstants.generateSmsOtpHintForCharacterPosition(2))),
                    FormNode(firstPos1, autofillHints = listOf(HintConstants.generateSmsOtpHintForCharacterPosition(1))),
                    FormNode(duplicatePos1, autofillHints = listOf(HintConstants.generateSmsOtpHintForCharacterPosition(1))),
                ),
            )

        assertEquals(AutofillForm.Otp(OtpFormFields(listOf(firstPos1, pos2))), form)
    }

    @Test
    fun `six unpositioned OTP nodes are kept in tree order as split-digit boxes`() {
        val boxes = List(6) { nextId() }
        val nodes = boxes.map { FormNode(it, autofillHints = listOf(HintConstants.AUTOFILL_HINT_2FA_APP_OTP)) }

        assertEquals(AutofillForm.Otp(OtpFormFields(boxes)), classifyForm(nodes))
    }

    @Test
    fun `four single-char maxlength OTP nodes are kept in tree order as split-digit boxes`() {
        val boxes = List(4) { nextId() }
        val nodes =
            boxes.map {
                FormNode(it, autofillHints = listOf("one-time-code"), htmlAttributes = listOf("maxlength" to "1"))
            }

        assertEquals(AutofillForm.Otp(OtpFormFields(boxes)), classifyForm(nodes))
    }

    @Test
    fun `unpositioned OTP split-box bounds keep 6 to 8 boxes split and collapse 5, 9, or mixed boxes`() {
        val eightBoxes = List(8) { nextId() }
        assertEquals(
            AutofillForm.Otp(OtpFormFields(eightBoxes)),
            classifyForm(eightBoxes.map { FormNode(it, autofillHints = listOf(HintConstants.AUTOFILL_HINT_2FA_APP_OTP)) }),
        )

        val fiveBoxes = List(5) { nextId() }
        assertEquals(
            AutofillForm.Otp(OtpFormFields(listOf(fiveBoxes.first()))),
            classifyForm(fiveBoxes.map { FormNode(it, autofillHints = listOf("one-time-code")) }),
        )

        val nineBoxes = List(9) { nextId() }
        assertEquals(
            AutofillForm.Otp(OtpFormFields(listOf(nineBoxes.first()))),
            classifyForm(nineBoxes.map { FormNode(it, autofillHints = listOf("one-time-code")) }),
        )

        val first = nextId()
        val second = nextId()
        assertEquals(
            AutofillForm.Otp(OtpFormFields(listOf(first))),
            classifyForm(
                listOf(
                    FormNode(first, autofillHints = listOf("one-time-code"), htmlAttributes = listOf("maxlength" to "1")),
                    FormNode(second, autofillHints = listOf("one-time-code")),
                ),
            ),
        )
    }

    @Test
    fun `two non-single-char OTP nodes fall back to the first box`() {
        val first = nextId()
        val second = nextId()
        val nodes =
            listOf(
                FormNode(first, autofillHints = listOf("one-time-code")),
                FormNode(second, autofillHints = listOf("one-time-code")),
            )

        assertEquals(AutofillForm.Otp(OtpFormFields(listOf(first))), classifyForm(nodes))
    }

    @Test
    fun `a masked password field with an explicit one-time-code hint classifies as OTP`() {
        val otpId = nextId()
        val form =
            classifyForm(
                listOf(
                    FormNode(
                        otpId,
                        autofillHints = listOf("one-time-code"),
                        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD,
                        htmlAttributes = listOf("type" to "password"),
                    ),
                ),
            )

        assertEquals(AutofillForm.Otp(OtpFormFields(listOf(otpId))), form)
    }

    @Test
    fun `explicit login hints and non-OTP HTML input types are not overridden by OTP name heuristics`() {
        val usernameId = nextId()
        assertEquals(
            AutofillForm.Login(usernameId = usernameId, passwordId = null),
            classifyForm(
                listOf(
                    FormNode(
                        usernameId,
                        autofillHints = listOf(View.AUTOFILL_HINT_USERNAME),
                        htmlAttributes = listOf("type" to "text", "name" to "otp_user"),
                    ),
                ),
            ),
        )

        val passwordId = nextId()
        assertEquals(
            AutofillForm.Login(usernameId = null, passwordId = passwordId),
            classifyForm(
                listOf(
                    FormNode(
                        passwordId,
                        htmlAttributes = listOf("type" to "password", "name" to "otp"),
                    ),
                ),
            ),
        )

        assertNull(
            classifyForm(
                listOf(
                    FormNode(
                        nextId(),
                        htmlAttributes = listOf("type" to "hidden", "name" to "otp_token"),
                    ),
                ),
            ),
        )
    }

    @Test
    fun `login and OTP on the same screen classify as a combined login form`() {
        val userId = nextId()
        val passId = nextId()
        val otpId = nextId()
        val form =
            classifyForm(
                listOf(
                    FormNode(userId, autofillHints = listOf(View.AUTOFILL_HINT_USERNAME)),
                    FormNode(passId, autofillHints = listOf(View.AUTOFILL_HINT_PASSWORD)),
                    FormNode(otpId, autofillHints = listOf(HintConstants.AUTOFILL_HINT_2FA_APP_OTP)),
                ),
            )

        assertEquals(AutofillForm.Login(userId, passId, OtpFormFields(listOf(otpId))), form)
        assertEquals(listOf(userId, passId, otpId), form?.ids)
    }

    @Test
    fun `card fields take precedence over login and OTP fields`() {
        val cardId = nextId()
        val cvvId = nextId()
        val userId = nextId()
        val otpId = nextId()
        val form =
            classifyForm(
                listOf(
                    FormNode(userId, autofillHints = listOf(View.AUTOFILL_HINT_USERNAME)),
                    FormNode(cardId, autofillHints = listOf(View.AUTOFILL_HINT_CREDIT_CARD_NUMBER)),
                    FormNode(cvvId, autofillHints = listOf(View.AUTOFILL_HINT_CREDIT_CARD_SECURITY_CODE)),
                    FormNode(otpId, autofillHints = listOf("one-time-code")),
                ),
            )

        assertEquals(
            AutofillForm.Card(CardFormFields(cardId, cvvId, null, null, null, null, null, null)),
            form,
        )
    }

    @Test
    fun `a card-number-only form and a CVV-only form each classify as a card form`() {
        val numberId = nextId()
        assertEquals(
            AutofillForm.Card(CardFormFields(numberId, null, null, null, null, null, null, null)),
            classifyForm(listOf(FormNode(numberId, autofillHints = listOf(View.AUTOFILL_HINT_CREDIT_CARD_NUMBER)))),
        )

        val cvvId = nextId()
        assertEquals(
            AutofillForm.Card(CardFormFields(null, cvvId, null, null, null, null, null, null)),
            classifyForm(listOf(FormNode(cvvId, autofillHints = listOf(View.AUTOFILL_HINT_CREDIT_CARD_SECURITY_CODE)))),
        )
    }

    @Test
    fun `duplicate card field nodes keep the first node for each field`() {
        val firstNumberId = nextId()
        val secondNumberId = nextId()
        val firstCvvId = nextId()
        val secondCvvId = nextId()

        val form =
            classifyForm(
                listOf(
                    FormNode(firstNumberId, autofillHints = listOf(View.AUTOFILL_HINT_CREDIT_CARD_NUMBER)),
                    FormNode(secondNumberId, autofillHints = listOf(View.AUTOFILL_HINT_CREDIT_CARD_NUMBER)),
                    FormNode(firstCvvId, autofillHints = listOf(View.AUTOFILL_HINT_CREDIT_CARD_SECURITY_CODE)),
                    FormNode(secondCvvId, autofillHints = listOf(View.AUTOFILL_HINT_CREDIT_CARD_SECURITY_CODE)),
                ),
            )

        assertEquals(
            AutofillForm.Card(CardFormFields(firstNumberId, firstCvvId, null, null, null, null, null, null)),
            form,
        )
    }

    @Test
    fun `classifyForm extracts all card fields and expiry digit lengths`() {
        val numberId = nextId()
        val cvvId = nextId()
        val monthId = nextId()
        val yearId = nextId()
        val dateId = nextId()
        val nameId = nextId()

        val form =
            classifyForm(
                listOf(
                    FormNode(numberId, autofillHints = listOf(View.AUTOFILL_HINT_CREDIT_CARD_NUMBER)),
                    FormNode(cvvId, autofillHints = listOf(View.AUTOFILL_HINT_CREDIT_CARD_SECURITY_CODE)),
                    FormNode(monthId, autofillHints = listOf(View.AUTOFILL_HINT_CREDIT_CARD_EXPIRATION_MONTH)),
                    FormNode(
                        yearId,
                        autofillHints = listOf(View.AUTOFILL_HINT_CREDIT_CARD_EXPIRATION_YEAR),
                        htmlAttributes = listOf("maxlength" to "2"),
                    ),
                    FormNode(
                        dateId,
                        autofillHints = listOf(View.AUTOFILL_HINT_CREDIT_CARD_EXPIRATION_DATE),
                        htmlAttributes = listOf("maxlength" to "7"),
                    ),
                    FormNode(nameId, autofillHints = listOf(View.AUTOFILL_HINT_NAME)),
                ),
            )

        assertEquals(
            AutofillForm.Card(CardFormFields(numberId, cvvId, monthId, yearId, dateId, nameId, expiryYearDigits = 2, expiryDateDigits = 4)),
            form,
        )
    }

    @Test
    fun `a form with only a name hint and a username field classifies as login, not card`() {
        val nameId = nextId()
        val userId = nextId()
        val form =
            classifyForm(
                listOf(
                    FormNode(nameId, autofillHints = listOf(View.AUTOFILL_HINT_NAME)),
                    FormNode(userId, autofillHints = listOf(View.AUTOFILL_HINT_USERNAME)),
                ),
            )

        assertEquals(AutofillForm.Login(usernameId = userId, passwordId = null), form)
    }

    @Test
    fun `every AutofillForm kind round-trips through an Intent and empty forms return null`() {
        val forms =
            listOf(
                AutofillForm.Login(nextId(), nextId()),
                AutofillForm.Login(nextId(), null),
                AutofillForm.Login(null, nextId()),
                AutofillForm.Login(nextId(), nextId(), OtpFormFields(listOf(nextId()))),
                AutofillForm.Card(CardFormFields(nextId(), nextId(), nextId(), nextId(), nextId(), nextId(), 2, 4)),
                AutofillForm.Otp(OtpFormFields(List(6) { nextId() })),
            )

        for (form in forms) {
            val intent = Intent()
            form.putInto(intent)
            assertEquals(form, AutofillForm.from(intent))
        }

        val emptyForms =
            listOf(
                AutofillForm.Login(null, null),
                AutofillForm.Card(CardFormFields(null, null, null, null, null, null, null, null)),
                AutofillForm.Otp(OtpFormFields(emptyList())),
            )
        for (empty in emptyForms) {
            val intent = Intent()
            empty.putInto(intent)
            assertNull(AutofillForm.from(intent))
        }
        assertNull(AutofillForm.from(Intent()))

        for (target in listOf(FillTarget.Web("github.com"), FillTarget.App("com.discord.android"))) {
            val intent = Intent()
            target.putInto(intent)
            assertEquals(target, FillTarget.from(intent))
        }
        assertNull(FillTarget.from(Intent()))
    }
}
