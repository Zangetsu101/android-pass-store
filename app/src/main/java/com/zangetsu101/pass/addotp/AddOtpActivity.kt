// SPDX-License-Identifier: GPL-3.0-or-later
package com.zangetsu101.pass.addotp

import android.content.Intent
import android.os.Bundle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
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
import com.zangetsu101.pass.browser.EntryDetailScreen
import com.zangetsu101.pass.browser.EntryDetailViewModel
import com.zangetsu101.pass.keymanagement.session.SessionOperations
import com.zangetsu101.pass.keymanagement.session.SessionState
import com.zangetsu101.pass.passstore.EntryWriter
import com.zangetsu101.pass.session.SessionStartScreen
import com.zangetsu101.pass.session.SessionStartViewModel
import com.zangetsu101.pass.ui.components.PassScaffold
import com.zangetsu101.pass.ui.theme.PassTheme
import dagger.hilt.android.AndroidEntryPoint
import java.util.UUID
import javax.inject.Inject

/**
 * Opens an OTP Link, for example from the camera app, and saves its OTP Line to the store.
 * It runs in its own task affinity, so back always returns to the app that sent the link.
 * A new link while the screen is on top starts the flow again in the same activity.
 */
@AndroidEntryPoint
class AddOtpActivity : FragmentActivity() {
    @Inject lateinit var entryWriter: EntryWriter

    @Inject lateinit var sessionOperations: SessionOperations

    private var request by mutableStateOf(LinkRequest(0, ""))

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        request = LinkRequest(0, intent?.dataString.orEmpty())
        enableEdgeToEdge()
        setContent {
            PassTheme {
                val snackbar = remember { SnackbarHostState() }
                LaunchedEffect(entryWriter) {
                    entryWriter.pushFailures.collect { snackbar.showSnackbar("saved locally · push failed") }
                }
                Box(Modifier.fillMaxSize()) {
                    key(
                        request.count,
                    ) { AddOtpFlow("add-otp-${request.count}", request.link, sessionOperations, onClose = ::finish, onSetUp = ::openApp) }
                    SnackbarHost(
                        hostState = snackbar,
                        modifier = Modifier.align(Alignment.BottomCenter).windowInsetsPadding(WindowInsets.safeDrawing),
                    )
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

/** A link and its number among the links that this activity opened. Each link gets its own view models. */
private data class LinkRequest(
    val count: Int,
    val link: String,
)

@Composable
private fun AddOtpFlow(
    flowKey: String,
    link: String,
    sessionOperations: SessionOperations,
    onClose: () -> Unit,
    onSetUp: () -> Unit,
) {
    val viewModel =
        hiltViewModel<AddOtpViewModel, AddOtpViewModel.Factory>(key = flowKey, creationCallback = { factory -> factory.create(link) })
    val activity = LocalActivity.current as FragmentActivity
    val sessionState by sessionOperations.sessionState.collectAsState()
    when (val state = viewModel.state.collectAsState().value) {
        AddOtpUiState.Loading -> {
            PassScaffold {}
        }

        is AddOtpUiState.Rejected -> {
            AddOtpRejected(state, onClose, onSetUp)
        }

        is AddOtpUiState.Form -> {
            if (state.unlock == TargetUnlock.NeedsSession) {
                SessionGate(onSuccess = { viewModel.decrypt(activity) }, onBack = viewModel::cancelSession)
            } else {
                AddOtpForm(viewModel, state, onClose)
            }
        }

        is AddOtpUiState.Saved -> {
            SavedEntryDetail(flowKey, state, sessionState is SessionState.Active, onClose)
        }
    }
}

/**
 * Entry detail of the saved entry, as the only screen of this flow.
 * The first entry detail shows the entry that the form decrypted, so it does not decrypt again.
 * After the session ends, the passphrase starts a new entry detail, which decrypts again.
 */
@Composable
private fun SavedEntryDetail(
    flowKey: String,
    state: AddOtpUiState.Saved,
    sessionActive: Boolean,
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
    val viewModel =
        hiltViewModel<EntryDetailViewModel, EntryDetailViewModel.Factory>(
            key = "$flowKey-entry-detail-$generation",
            creationCallback = { factory -> factory.create(state.entry) },
        )
    if (generation == 0) remember(viewModel) { viewModel.showSavedEntry(state.saved) }
    EntryDetailScreen(
        viewModel = viewModel,
        onBack = onClose,
        sessionActive = sessionActive,
        onSessionRequired = { needsSession = true },
    )
}

/** The passphrase screen of the app. */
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
