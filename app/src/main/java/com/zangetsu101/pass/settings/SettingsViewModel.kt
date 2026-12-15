// SPDX-License-Identifier: GPL-3.0-or-later
package com.zangetsu101.pass.settings

import android.content.Context
import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.zangetsu101.pass.autofill.AutofillHistory
import com.zangetsu101.pass.gitsync.GitSync
import com.zangetsu101.pass.gitsync.deleteRepoFolder
import com.zangetsu101.pass.keymanagement.KeyManagement
import com.zangetsu101.pass.keymanagement.gpg.GpgKeyStore
import com.zangetsu101.pass.keymanagement.session.SessionOperations
import com.zangetsu101.pass.keymanagement.session.SessionState
import com.zangetsu101.pass.preferences.AppPreferences
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.time.Instant
import javax.inject.Inject
import javax.inject.Named

enum class ClearResult(
    val message: String?,
    val opensOnboarding: Boolean,
) {
    /** The app could not clear the preferences, so it deleted nothing and stays set up. */
    NOTHING_DELETED("could not delete the local store · try again", false),

    /** The app cleared the preferences, so it is not set up, but some keys or files are left. */
    SOME_DATA_LEFT("could not delete some local data", true),

    ALL_DELETED(null, true),
}

data class SettingsUiState(
    val clearing: Boolean = false,
    val lastSyncTime: Instant? = null,
    val syncStatusLoaded: Boolean = false,
)

@HiltViewModel
class SettingsViewModel
    @Inject
    constructor(
        @ApplicationContext private val context: Context,
        private val sessionOperations: SessionOperations,
        private val keyManagement: KeyManagement,
        private val gpgKeyOperations: GpgKeyStore,
        private val appPreferences: AppPreferences,
        private val gitSync: GitSync,
        private val autofillHistory: AutofillHistory,
        @Named("IoDispatcher") private val ioDispatcher: CoroutineDispatcher,
    ) : ViewModel() {
        private val _state = MutableStateFlow(SettingsUiState())
        val state: StateFlow<SettingsUiState> = _state.asStateFlow()

        private val _gpgKeyInfo = MutableStateFlow<Pair<String, String>?>(null)
        val gpgKeyInfo: StateFlow<Pair<String, String>?> = _gpgKeyInfo.asStateFlow()

        val sessionActive: StateFlow<Boolean> =
            sessionOperations.sessionState
                .map { it is SessionState.Active }
                .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), false)

        val sshPublicKey: StateFlow<String?> =
            appPreferences.sshPublicKey
                .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

        val remoteUrl: StateFlow<String> =
            appPreferences.remoteUrl
                .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), "")

        val sessionTimeoutMinutes: StateFlow<Int> =
            appPreferences.sessionTimeoutMinutes
                .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), 5)

        val clipboardTimeoutSeconds: StateFlow<Int> =
            appPreferences.clipboardTimeoutSeconds
                .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), 45)

        val defaultViewTree: StateFlow<Boolean> =
            appPreferences.defaultViewTree
                .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), true)

        init {
            viewModelScope.launch {
                val status = runCatching { gitSync.syncStatus() }.getOrNull()
                _state.update { it.copy(lastSyncTime = status?.lastSyncTime, syncStatusLoaded = true) }
            }
            viewModelScope.launch(ioDispatcher) {
                _gpgKeyInfo.value = gpgKeyOperations.getGpgKeyInfo()
            }
        }

        fun setSessionTimeout(minutes: Int) {
            viewModelScope.launch { appPreferences.setSessionTimeout(minutes) }
        }

        fun setClipboardTimeout(seconds: Int) {
            viewModelScope.launch { appPreferences.setClipboardTimeout(seconds) }
        }

        fun setDefaultView(tree: Boolean) {
            viewModelScope.launch { appPreferences.setDefaultViewTree(tree) }
        }

        fun clearSession() {
            sessionOperations.endSession()
        }

        fun clearAutofillHistory(onResult: (cleared: Boolean) -> Unit) {
            viewModelScope.launch { onResult(tryStep("clear the Autofill History") { autofillHistory.clear() }) }
        }

        fun clearAllData(onResult: (ClearResult) -> Unit) {
            _state.update { it.copy(clearing = true) }
            viewModelScope.launch {
                val result =
                    if (!tryStep("clear the preferences") { appPreferences.clearAll() }) {
                        ClearResult.NOTHING_DELETED
                    } else {
                        val keysDeleted = tryStep("delete the keys") { withContext(ioDispatcher) { keyManagement.clearAllKeys() } }
                        val repoDeleted =
                            tryStep("delete the repo folder") {
                                withContext(ioDispatcher) { deleteRepoFolder(File(context.filesDir, "repo")) }
                            }
                        val historyCleared = tryStep("clear the Autofill History") { autofillHistory.clear() }
                        if (keysDeleted && repoDeleted && historyCleared) ClearResult.ALL_DELETED else ClearResult.SOME_DATA_LEFT
                    }
                _state.update { it.copy(clearing = false) }
                onResult(result)
            }
        }

        private suspend fun tryStep(
            action: String,
            step: suspend () -> Unit,
        ): Boolean =
            try {
                step()
                true
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                Log.w("Settings", "Could not $action", failure)
                false
            }
    }
