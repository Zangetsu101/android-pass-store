// SPDX-License-Identifier: GPL-3.0-or-later
package com.zangetsu101.pass.autofill

import android.os.Bundle
import androidx.activity.compose.setContent
import com.zangetsu101.pass.browser.AutofillSearchRoute
import com.zangetsu101.pass.ui.theme.PassTheme
import dagger.hilt.android.AndroidEntryPoint

@AndroidEntryPoint
class AutofillSearchActivity : AutofillBaseActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val form = AutofillForm.from(intent)
        if (form == null) {
            cancelAndFinish()
            return
        }

        val initialQuery = intent.getStringExtra(EXTRA_INITIAL_QUERY) ?: ""

        setContent {
            PassTheme {
                AutofillSearchRoute(
                    initialQuery = initialQuery,
                    onSelectEntry = { entry -> authenticate(entry, form) },
                )
            }
        }
    }

    companion object {
        const val EXTRA_INITIAL_QUERY = "initial_query"
    }
}
