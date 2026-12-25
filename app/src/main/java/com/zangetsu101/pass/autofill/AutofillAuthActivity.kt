// SPDX-License-Identifier: GPL-3.0-or-later
package com.zangetsu101.pass.autofill

import android.os.Bundle
import com.zangetsu101.pass.passstore.PassStore
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject

@AndroidEntryPoint
class AutofillAuthActivity : AutofillBaseActivity() {
    @Inject lateinit var passStore: PassStore

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val path = intent.getStringExtra(EXTRA_ENTRY_PATH)
        val entry = path?.let { p -> passStore.index.value.find { it.path == p } }
        val form = AutofillForm.from(intent)
        if (entry == null || form == null) {
            cancelAndFinish()
            return
        }

        authenticate(entry, form)
    }

    companion object {
        const val EXTRA_ENTRY_PATH = "entry_path"
    }
}
