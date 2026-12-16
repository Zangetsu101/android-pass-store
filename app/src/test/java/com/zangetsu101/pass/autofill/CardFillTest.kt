// SPDX-License-Identifier: GPL-3.0-or-later
package com.zangetsu101.pass.autofill

import android.content.Context
import android.view.View
import androidx.test.core.app.ApplicationProvider
import com.zangetsu101.pass.passstore.EntryText
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30, 35])
class CardFillTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val numberId = View(context).autofillId
    private val cvvId = View(context).autofillId
    private val monthId = View(context).autofillId
    private val yearId = View(context).autofillId
    private val dateId = View(context).autofillId
    private val nameId = View(context).autofillId

    private fun fields(
        yearDigits: Int? = null,
        dateDigits: Int? = null,
    ) = CardFormFields(numberId, cvvId, monthId, yearId, dateId, nameId, yearDigits, dateDigits)

    private fun fill(
        plaintext: String,
        fields: CardFormFields = fields(),
    ) = cardFill(EntryText.read(plaintext).card, fields).map { (id, value) -> id to value.textValue.toString() }

    @Test
    fun `card fill writes each field from the Note Fields`() {
        assertEquals(
            listOf(
                numberId to "4111111111111111",
                cvvId to "123",
                monthId to "03",
                yearId to "27",
                dateId to "03/2027",
                nameId to "J Doe",
            ),
            fill("4111111111111111\ncvv: 123\nexpiry: 3/27\ncardholder: J Doe\n", fields(yearDigits = 2, dateDigits = 4)),
        )
    }

    @Test
    fun `card fill writes the digits of a number with spaces and the first cvv`() {
        assertEquals(
            listOf(numberId to "4532015112830366", cvvId to "111"),
            fill("4532 0151 1283 0366\ncvv: 111\ncvv: 222\n"),
        )
    }

    @Test
    fun `card fill skips a cvv without a space and a key with a space`() {
        assertEquals(listOf(numberId to "4111111111111111"), fill("4111111111111111\ncvv:123\nCard Holder: J Doe\n"))
    }

    @Test
    fun `card fill skips a field that the form does not have`() {
        val form = fields().copy(cvvId = null, expiryDateId = null)
        assertEquals(
            listOf(numberId to "4111111111111111", monthId to "03", yearId to "2027", nameId to "J Doe"),
            fill("4111111111111111\ncvv: 123\nexpiry: 03/27\ncardholder: J Doe\n", form),
        )
    }

    @Test
    fun `card fill keeps the expiry as written when the date field has no known length`() {
        assertEquals(
            listOf(numberId to "4111", monthId to "03", yearId to "2027", dateId to "3/27"),
            fill("4111\nexpiry: 3/27\n"),
        )
        assertEquals(listOf(numberId to "4111", dateId to "soon"), fill("4111\nexpiry: soon\n"))
    }
}
