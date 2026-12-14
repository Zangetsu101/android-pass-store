// SPDX-License-Identifier: GPL-3.0-or-later
package com.zangetsu101.pass.addotp

import android.content.Intent
import android.os.Bundle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.fragment.app.FragmentActivity
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import com.zangetsu101.pass.MainActivity
import com.zangetsu101.pass.browser.SavedEntryDetailRoute
import com.zangetsu101.pass.browser.platform.EntryUnlocker
import com.zangetsu101.pass.browser.platform.LocalEntryUnlocker
import com.zangetsu101.pass.decryption.Decryption
import com.zangetsu101.pass.passstore.EntryWriter
import com.zangetsu101.pass.session.SessionStartScreen
import com.zangetsu101.pass.session.SessionStartViewModel
import com.zangetsu101.pass.ui.components.PassScaffold
import com.zangetsu101.pass.ui.theme.PassTheme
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
        request = LinkRequest(0, intent?.dataString.orEmpty())
        enableEdgeToEdge()
        val unlocker = EntryUnlocker { entry -> decryption.decryptForEntryDetail(entry, this) }
        setContent {
            CompositionLocalProvider(LocalEntryUnlocker provides unlocker) {
                PassTheme {
                    val snackbar = remember { SnackbarHostState() }
                    LaunchedEffect(entryWriter) {
                        entryWriter.pushFailures.collect { snackbar.showSnackbar("saved locally · push failed") }
                    }
                    Box(Modifier.fillMaxSize()) {
                        key(
                            request.count,
                        ) { AddOtpFlow("add-otp-${request.count}", request.link, onClose = ::finish, onSetUp = ::openApp) }
                        SnackbarHost(
                            hostState = snackbar,
                            modifier = Modifier.align(Alignment.BottomCenter).windowInsetsPadding(WindowInsets.safeDrawing),
                        )
                    }
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        request = LinkRequest(request.count + 1, intent.dataString.orEmpty())
    }

    private fun openApp() {
        startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        finish()
    }
}

private data class LinkRequest(
    val count: Int,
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
        saved = state.saved,
        showSaved = generation == 0,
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
