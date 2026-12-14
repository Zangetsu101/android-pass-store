// SPDX-License-Identifier: GPL-3.0-or-later
package com.zangetsu101.pass.addotp

import android.content.Intent
import android.os.Bundle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.fragment.app.FragmentActivity
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import com.zangetsu101.pass.MainActivity
import com.zangetsu101.pass.browser.SavedEntryDetailRoute
import com.zangetsu101.pass.browser.platform.EntryScreenHost
import com.zangetsu101.pass.browser.platform.LocalEntryUnlocker
import com.zangetsu101.pass.decryption.Decryption
import com.zangetsu101.pass.passstore.EntryWriter
import com.zangetsu101.pass.session.SessionStartScreen
import com.zangetsu101.pass.session.SessionStartViewModel
import com.zangetsu101.pass.ui.components.PassScaffold
import dagger.hilt.android.AndroidEntryPoint
import java.util.UUID
import javax.inject.Inject

@AndroidEntryPoint
class AddOtpActivity : FragmentActivity() {
    @Inject lateinit var entryWriter: EntryWriter

    @Inject lateinit var decryption: Decryption

    private var request by mutableStateOf(LinkRequest(0, ""))

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // A keyed view model stays in the activity until the activity finishes, also through recreation.
        request = LinkRequest(savedInstanceState?.getInt(FLOW_ID_KEY) ?: 0, intent?.dataString.orEmpty())
        enableEdgeToEdge()
        setContent {
            EntryScreenHost(this, decryption, entryWriter) {
                key(request.flowId) { AddOtpFlow("add-otp-${request.flowId}", request.link, onClose = ::finish, onSetUp = ::openApp) }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        request = LinkRequest(request.flowId + 1, intent.dataString.orEmpty())
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putInt(FLOW_ID_KEY, request.flowId)
    }

    private fun openApp() {
        startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        finish()
    }
}

private const val FLOW_ID_KEY = "flow_id"

private data class LinkRequest(
    val flowId: Int,
    val link: String,
)

@Composable
private fun AddOtpFlow(
    flowKey: String,
    link: String,
    onClose: () -> Unit,
    onSetUp: () -> Unit,
) {
    val viewModel =
        hiltViewModel<AddOtpViewModel, AddOtpViewModel.Factory>(key = flowKey, creationCallback = { factory -> factory.create(link) })
    val unlocker = LocalEntryUnlocker.current
    when (val state = viewModel.state.collectAsState().value) {
        AddOtpUiState.Loading -> {
            PassScaffold {}
        }

        is AddOtpUiState.Rejected -> {
            AddOtpRejected(state, onClose, onSetUp)
        }

        is AddOtpUiState.Form -> {
            if (state.unlock == TargetUnlock.NeedsSession) {
                SessionGate(onSuccess = { viewModel.decrypt(unlocker) }, onBack = viewModel::cancelSession)
            } else {
                AddOtpForm(viewModel, state, onClose)
            }
        }

        is AddOtpUiState.Saved -> {
            SavedEntryDetail(flowKey, state, onClose)
        }
    }
}

@Composable
private fun SavedEntryDetail(
    flowKey: String,
    state: AddOtpUiState.Saved,
    onClose: () -> Unit,
) {
    var generation by rememberSaveable { mutableIntStateOf(0) }
    var needsSession by rememberSaveable { mutableStateOf(false) }
    if (needsSession) {
        SessionGate(
            onSuccess = {
                generation++
                needsSession = false
            },
            onBack = onClose,
        )
        return
    }
    SavedEntryDetailRoute(
        entry = state.entry,
        saved = state.saved.takeIf { generation == 0 },
        viewModelKey = "$flowKey-entry-detail-$generation",
        onBack = onClose,
        onSessionRequired = { needsSession = true },
    )
}

@Composable
private fun SessionGate(
    onSuccess: () -> Unit,
    onBack: () -> Unit,
) {
    val keyForEachShow = rememberSaveable { "session-start-${UUID.randomUUID()}" }
    val viewModel: SessionStartViewModel = hiltViewModel(key = keyForEachShow)
    BackHandler(onBack = onBack)
    SessionStartScreen(viewModel = viewModel, onSuccess = onSuccess)
}
