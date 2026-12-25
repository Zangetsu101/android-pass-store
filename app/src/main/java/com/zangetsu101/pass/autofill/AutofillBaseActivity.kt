// SPDX-License-Identifier: GPL-3.0-or-later
package com.zangetsu101.pass.autofill

import android.content.Intent
import android.service.autofill.Dataset
import android.view.autofill.AutofillManager
import android.widget.RemoteViews
import android.widget.Toast
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.fragment.app.FragmentActivity
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.lifecycleScope
import com.zangetsu101.pass.decryption.Decryption
import com.zangetsu101.pass.decryption.DecryptionError
import com.zangetsu101.pass.keymanagement.session.SessionError
import com.zangetsu101.pass.passstore.PassEntry
import com.zangetsu101.pass.session.SessionStartScreen
import com.zangetsu101.pass.session.SessionStartViewModel
import com.zangetsu101.pass.ui.theme.PassTheme
import kotlinx.coroutines.launch
import java.time.Clock
import javax.inject.Inject

abstract class AutofillBaseActivity : FragmentActivity() {
    @AutofillDecryption @Inject
    lateinit var decryption: Decryption

    @Inject lateinit var autofillHistory: AutofillHistory

    @Inject lateinit var clock: Clock

    /**
     * Renders the unlock screen in-place. On success [onUnlocked] runs in the same activity,
     * letting the caller retry decryption and return the autofill result without a second
     * activity hop.
     */
    private fun showSessionGate(onUnlocked: () -> Unit) {
        enableEdgeToEdge()
        setContent {
            PassTheme {
                val vm: SessionStartViewModel = hiltViewModel()
                SessionStartScreen(viewModel = vm, onSuccess = onUnlocked)
            }
        }
    }

    protected fun authenticate(
        entry: PassEntry,
        form: AutofillForm,
    ) {
        lifecycleScope.launch {
            try {
                val decrypted = decryption.decrypt(entry, this@AutofillBaseActivity)
                val fields =
                    when (val outcome = resolveFill(form, decrypted, clock.instant().epochSecond)) {
                        is FillOutcome.Values -> {
                            outcome.fields
                        }

                        is FillOutcome.Empty -> {
                            outcome.reason.userMessage?.let {
                                Toast.makeText(this@AutofillBaseActivity, it, Toast.LENGTH_SHORT).show()
                            }
                            cancelAndFinish()
                            return@launch
                        }
                    }

                val label = "${entry.username}${entry.domain?.let { " ($it)" } ?: ""}"
                val presentation =
                    RemoteViews(packageName, android.R.layout.simple_list_item_1).apply {
                        setTextViewText(android.R.id.text1, label)
                    }

                // setValue(AutofillId, AutofillValue, RemoteViews) deprecated in API 33; replacement requires minSdk 33
                @Suppress("DEPRECATION")
                val dataset =
                    Dataset
                        .Builder()
                        .apply {
                            fields.forEach { (id, value) -> setValue(id, value, presentation) }
                        }.build()

                if (form is AutofillForm.Card || !entry.isCard) recordFill(entry, form.kind)
                val replyIntent =
                    Intent().apply {
                        putExtra(AutofillManager.EXTRA_AUTHENTICATION_RESULT, dataset)
                    }
                setResult(RESULT_OK, replyIntent)
                finish()
            } catch (e: SessionError.NoActiveSession) {
                showSessionGate { authenticate(entry, form) }
            } catch (e: DecryptionError) {
                cancelAndFinish()
            } catch (e: Exception) {
                cancelAndFinish()
            }
        }
    }

    private suspend fun recordFill(
        entry: PassEntry,
        kind: FillKind,
    ) {
        val fillTarget = intent.getStringExtra(EXTRA_FILL_TARGET) ?: return
        autofillHistory.record(fillTarget, entry, kind)
    }

    protected fun cancelAndFinish() {
        setResult(RESULT_CANCELED)
        finish()
    }

    companion object {
        const val EXTRA_FILL_TARGET = "fill_target"
    }
}
