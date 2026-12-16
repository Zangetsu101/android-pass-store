// SPDX-License-Identifier: GPL-3.0-or-later
package com.zangetsu101.pass.autofill

import android.content.Intent
import android.service.autofill.Dataset
import android.view.autofill.AutofillId
import android.view.autofill.AutofillManager
import android.widget.RemoteViews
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
import javax.inject.Inject

abstract class AutofillBaseActivity : FragmentActivity() {
    @AutofillDecryption @Inject
    lateinit var decryption: Decryption

    @Inject lateinit var autofillHistory: AutofillHistory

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
        usernameId: AutofillId?,
        passwordId: AutofillId?,
    ) {
        lifecycleScope.launch {
            try {
                val decrypted = decryption.decrypt(entry, this@AutofillBaseActivity)
                if (decrypted.text.secret.isEmpty()) {
                    cancelAndFinish()
                    return@launch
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
                            loginFill(decrypted, usernameId, passwordId).forEach { (id, value) -> setValue(id, value, presentation) }
                        }.build()

                if (!entry.isCard) recordFill(entry)
                val replyIntent =
                    Intent().apply {
                        putExtra(AutofillManager.EXTRA_AUTHENTICATION_RESULT, dataset)
                    }
                setResult(RESULT_OK, replyIntent)
                finish()
            } catch (e: SessionError.NoActiveSession) {
                showSessionGate { authenticate(entry, usernameId, passwordId) }
            } catch (e: DecryptionError) {
                cancelAndFinish()
            } catch (e: Exception) {
                cancelAndFinish()
            }
        }
    }

    protected fun authenticateCard(
        entry: PassEntry,
        fields: CardFormFields,
    ) {
        lifecycleScope.launch {
            try {
                val decrypted = decryption.decrypt(entry, this@AutofillBaseActivity)
                if (decrypted.text.secret.isEmpty()) {
                    cancelAndFinish()
                    return@launch
                }

                val label = "${entry.username}${entry.domain?.let { " ($it)" } ?: ""}"
                val presentation =
                    RemoteViews(packageName, android.R.layout.simple_list_item_1).apply {
                        setTextViewText(android.R.id.text1, label)
                    }

                @Suppress("DEPRECATION")
                val dataset =
                    Dataset
                        .Builder()
                        .apply {
                            cardFill(decrypted.text.card, fields).forEach { (id, value) -> setValue(id, value, presentation) }
                        }.build()

                recordFill(entry)
                val replyIntent =
                    Intent().apply {
                        putExtra(AutofillManager.EXTRA_AUTHENTICATION_RESULT, dataset)
                    }
                setResult(RESULT_OK, replyIntent)
                finish()
            } catch (e: SessionError.NoActiveSession) {
                showSessionGate { authenticateCard(entry, fields) }
            } catch (e: DecryptionError) {
                cancelAndFinish()
            } catch (e: Exception) {
                cancelAndFinish()
            }
        }
    }

    private suspend fun recordFill(entry: PassEntry) {
        val fillTarget = intent.getStringExtra(EXTRA_FILL_TARGET) ?: return
        autofillHistory.record(fillTarget, entry)
    }

    protected fun cancelAndFinish() {
        setResult(RESULT_CANCELED)
        finish()
    }

    companion object {
        const val EXTRA_FILL_TARGET = "fill_target"
    }
}
