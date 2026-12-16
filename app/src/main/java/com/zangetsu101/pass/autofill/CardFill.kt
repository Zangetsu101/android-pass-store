// SPDX-License-Identifier: GPL-3.0-or-later
package com.zangetsu101.pass.autofill

import android.view.autofill.AutofillId
import android.view.autofill.AutofillValue
import com.zangetsu101.pass.passstore.CardDetails

/** The values that a card fill writes into the [fields] of a form. A field with no value in the [card] stays empty. */
internal fun cardFill(
    card: CardDetails,
    fields: CardFormFields,
): List<Pair<AutofillId, AutofillValue>> {
    val expiry = card.expiryDate
    val expiryDate = fields.expiryDateDigits?.let { expiry?.dateText(it) } ?: card.expiry
    return listOf(
        fields.numberId to card.number,
        fields.cvvId to card.cvv,
        fields.expiryMonthId to expiry?.month,
        fields.expiryYearId to expiry?.yearText(fields.expiryYearDigits),
        fields.expiryDateId to expiryDate,
        fields.cardholderId to card.cardholder,
    ).mapNotNull { (id, value) -> if (id != null && value != null) id to AutofillValue.forText(value) else null }
}
