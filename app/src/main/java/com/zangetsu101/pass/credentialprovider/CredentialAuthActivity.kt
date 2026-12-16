// SPDX-License-Identifier: GPL-3.0-or-later
package com.zangetsu101.pass.credentialprovider

import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.annotation.RequiresApi
import androidx.credentials.GetCredentialResponse
import androidx.credentials.PasswordCredential
import androidx.credentials.provider.PendingIntentHandler
import androidx.fragment.app.FragmentActivity
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.lifecycleScope
import com.zangetsu101.pass.autofill.AutofillDecryption
import com.zangetsu101.pass.decryption.Decryption
import com.zangetsu101.pass.decryption.DecryptionError
import com.zangetsu101.pass.keymanagement.session.SessionError
import com.zangetsu101.pass.passstore.PassEntry
import com.zangetsu101.pass.passstore.PassStore
import com.zangetsu101.pass.session.SessionStartScreen
import com.zangetsu101.pass.session.SessionStartViewModel
import com.zangetsu101.pass.ui.theme.PassTheme
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.launch
import javax.inject.Inject

@RequiresApi(34)
@AndroidEntryPoint
class CredentialAuthActivity : FragmentActivity() {
    @Inject lateinit var passStore: PassStore

    @AutofillDecryption @Inject
    lateinit var decryption: Decryption

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val path = intent.getStringExtra(EXTRA_ENTRY_PATH)
        if (path == null) {
            setResult(RESULT_CANCELED)
            finish()
            return
        }

        val entry = passStore.index.value.find { it.path == path }
        if (entry == null) {
            setResult(RESULT_CANCELED)
            finish()
            return
        }

        authenticate(entry)
    }

    private fun authenticate(entry: PassEntry) {
        lifecycleScope.launch {
            try {
                val decrypted = decryption.decrypt(entry, this@CredentialAuthActivity)
                if (decrypted.text.secret.isEmpty()) {
                    setResult(RESULT_CANCELED)
                    finish()
                    return@launch
                }
                val credential = PasswordCredential(decrypted.username, decrypted.text.login.password)

                val resultData = Intent()
                PendingIntentHandler.setGetCredentialResponse(
                    resultData,
                    GetCredentialResponse(credential),
                )
                setResult(RESULT_OK, resultData)
                finish()
            } catch (e: SessionError.NoActiveSession) {
                showSessionGate { authenticate(entry) }
            } catch (e: DecryptionError) {
                setResult(RESULT_CANCELED)
                finish()
            } catch (e: Exception) {
                setResult(RESULT_CANCELED)
                finish()
            }
        }
    }

    private fun showSessionGate(onUnlocked: () -> Unit) {
        enableEdgeToEdge()
        setContent {
            PassTheme {
                val vm: SessionStartViewModel = hiltViewModel()
                SessionStartScreen(viewModel = vm, onSuccess = onUnlocked)
            }
        }
    }

    companion object {
        private const val EXTRA_ENTRY_PATH = "entry_path"

        fun createIntent(
            context: Context,
            entryPath: String,
            optionId: String,
        ): Intent =
            Intent(context, CredentialAuthActivity::class.java).apply {
                putExtra(EXTRA_ENTRY_PATH, entryPath)
            }
    }
}
