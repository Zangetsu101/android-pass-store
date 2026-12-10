// SPDX-License-Identifier: GPL-3.0-or-later
package com.zangetsu101.pass.autofill

import android.os.Bundle
import android.view.autofill.AutofillId
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.core.content.IntentCompat
import com.zangetsu101.pass.browser.AutofillCreateRoute
import com.zangetsu101.pass.browser.AutofillEntryKind
import com.zangetsu101.pass.ui.theme.PassTheme
import dagger.hilt.android.AndroidEntryPoint

@AndroidEntryPoint
class AutofillCreateActivity : AutofillBaseActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val cardFields = CardFormFields.from(intent)
        val kind =
            if (cardFields.ids.isEmpty()) {
                AutofillEntryKind.Login
            } else {
                AutofillEntryKind.Card(requiresSecurityCode = cardFields.numberId == null && cardFields.cvvId != null)
            }
        val usernameId = IntentCompat.getParcelableExtra(intent, AutofillAuthActivity.EXTRA_USERNAME_ID, AutofillId::class.java)
        val passwordId = IntentCompat.getParcelableExtra(intent, AutofillAuthActivity.EXTRA_PASSWORD_ID, AutofillId::class.java)
        if (kind == AutofillEntryKind.Login && usernameId == null && passwordId == null) {
            cancelAndFinish()
            return
        }

        val initialPath = intent.getStringExtra(EXTRA_INITIAL_PATH).orEmpty()

        enableEdgeToEdge()
        setContent {
            PassTheme {
                AutofillCreateRoute(
                    initialPath = initialPath,
                    kind = kind,
                    onCancel = ::cancelAndFinish,
                    onCreated = { entry ->
                        when (kind) {
                            AutofillEntryKind.Login -> authenticate(entry, usernameId, passwordId)
                            is AutofillEntryKind.Card -> authenticateCard(entry, cardFields)
                        }
                    },
                )
            }
        }
    }

    companion object {
        const val EXTRA_INITIAL_PATH = "initial_path"
    }
}
