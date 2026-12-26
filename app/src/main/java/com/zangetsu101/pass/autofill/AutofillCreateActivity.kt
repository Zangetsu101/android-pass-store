// SPDX-License-Identifier: GPL-3.0-or-later
package com.zangetsu101.pass.autofill

import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import com.zangetsu101.pass.browser.AutofillCreateRoute
import com.zangetsu101.pass.browser.AutofillEntryKind
import com.zangetsu101.pass.ui.theme.PassTheme
import dagger.hilt.android.AndroidEntryPoint

@AndroidEntryPoint
class AutofillCreateActivity : AutofillBaseActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val form = AutofillForm.from(intent)
        val kind =
            when (form) {
                is AutofillForm.Login -> {
                    AutofillEntryKind.Login
                }

                is AutofillForm.Card -> {
                    AutofillEntryKind.Card(requiresSecurityCode = form.fields.numberId == null && form.fields.cvvId != null)
                }

                is AutofillForm.Otp, null -> {
                    cancelAndFinish()
                    return
                }
            }

        val initialPath = intent.getStringExtra(EXTRA_INITIAL_PATH).orEmpty()

        enableEdgeToEdge()
        setContent {
            PassTheme {
                AutofillCreateRoute(
                    initialPath = initialPath,
                    kind = kind,
                    onCancel = ::cancelAndFinish,
                    onCreated = { entry -> authenticate(entry, form) },
                )
            }
        }
    }

    companion object {
        const val EXTRA_INITIAL_PATH = "initial_path"
    }
}
