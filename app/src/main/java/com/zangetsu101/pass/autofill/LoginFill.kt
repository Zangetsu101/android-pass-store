// SPDX-License-Identifier: GPL-3.0-or-later
package com.zangetsu101.pass.autofill

import android.view.autofill.AutofillId
import android.view.autofill.AutofillValue
import com.zangetsu101.pass.decryption.DecryptedEntry

/** The values that a login fill writes. The username comes from the [decrypted] entry, so a Username Line wins. */
internal fun loginFill(
    decrypted: DecryptedEntry,
    usernameId: AutofillId?,
    passwordId: AutofillId?,
): List<Pair<AutofillId, AutofillValue>> =
    listOfNotNull(
        usernameId?.let { it to AutofillValue.forText(decrypted.username) },
        passwordId?.let { it to AutofillValue.forText(decrypted.text.login.password) },
    )
