// SPDX-License-Identifier: GPL-3.0-or-later
package com.zangetsu101.pass.browser.detail

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.zangetsu101.pass.browser.edit.EntryEditorState
import com.zangetsu101.pass.browser.platform.BrowserClock
import com.zangetsu101.pass.browser.platform.EntryUnlocker
import com.zangetsu101.pass.browser.platform.SecretClipboard
import com.zangetsu101.pass.browser.unlock.EntryUnlock
import com.zangetsu101.pass.browser.unlock.UnlockState
import com.zangetsu101.pass.browser.unlock.combineState
import com.zangetsu101.pass.decryption.EntryEditSource
import com.zangetsu101.pass.generator.GeneratorSettings
import com.zangetsu101.pass.gitsync.FileCommitInfo
import com.zangetsu101.pass.gitsync.GitSync
import com.zangetsu101.pass.gitsync.SyncError
import com.zangetsu101.pass.keymanagement.session.SessionOperations
import com.zangetsu101.pass.otp.Otp
import com.zangetsu101.pass.passstore.EntrySaveError
import com.zangetsu101.pass.passstore.EntryWriter
import com.zangetsu101.pass.passstore.PassEntry
import com.zangetsu101.pass.passstore.type
import com.zangetsu101.pass.preferences.AppPreferences
import dagger.assisted.Assisted
import dagger.assisted.AssistedFactory
import dagger.assisted.AssistedInject
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.security.SecureRandom

/** The name in the entry detail header. After decryption, the Username Line wins over the file name. */
internal fun UnlockState.headerName(entry: PassEntry): String = (this as? UnlockState.Decrypted)?.credentials?.username ?: entry.username

internal sealed class GitStatus {
    data object Loading : GitStatus()

    data object Untracked : GitStatus()

    data class Tracked(
        val commitInfo: FileCommitInfo,
    ) : GitStatus()
}

internal data class EntryDetailUiState(
    val entry: PassEntry,
    val unlockState: UnlockState = UnlockState.Idle,
    val resumed: Boolean = false,
    val gitStatus: GitStatus = GitStatus.Loading,
    val clipboardTimeoutSeconds: Int = 45,
    val mode: EntryDetailMode = EntryDetailMode.ViewEntry,
    val deletion: EntryDeletion = EntryDeletion.Idle,
    val otpCopied: Boolean = false,
)

internal sealed interface EntryDeletion {
    data object Idle : EntryDeletion

    data object Confirming : EntryDeletion

    data object Deleting : EntryDeletion

    data object Deleted : EntryDeletion

    data class Failed(
        val message: String,
    ) : EntryDeletion
}

internal sealed interface EntryDetailMode {
    data object ViewEntry : EntryDetailMode

    data class EditEntry(
        val draft: EntryEditorState,
    ) : EntryDetailMode
}

@HiltViewModel(assistedFactory = EntryDetailViewModel.Factory::class)
internal class EntryDetailViewModel
    @AssistedInject
    constructor(
        @Assisted private val entry: PassEntry,
        private val clipboard: SecretClipboard,
        private val clock: BrowserClock,
        private val sessionOperations: SessionOperations,
        private val gitSync: GitSync,
        private val appPreferences: AppPreferences,
        private val entryWriter: EntryWriter,
    ) : ViewModel() {
        @AssistedFactory
        interface Factory {
            fun create(entry: PassEntry): EntryDetailViewModel
        }

        private val clipboardTimeoutSeconds =
            appPreferences.clipboardTimeoutSeconds.stateIn(viewModelScope, SharingStarted.Eagerly, 45)
        private val unlock = EntryUnlock(viewModelScope, clock, sessionOperations, clipboard, clipboardTimeoutSeconds)
        private val localState = MutableStateFlow(EntryDetailUiState(entry))

        val state: StateFlow<EntryDetailUiState> =
            combineState(localState, unlock.state) { detail, unlockState ->
                val isDecrypted = unlockState is UnlockState.Decrypted
                detail.copy(
                    unlockState = unlockState,
                    otpCopied = detail.otpCopied && isDecrypted,
                    deletion = if (!isDecrypted && detail.deletion == EntryDeletion.Confirming) EntryDeletion.Idle else detail.deletion,
                )
            }

        private val random = SecureRandom()
        private var otpHintJob: Job? = null
        private var initialUnlockStarted = false

        init {
            viewModelScope.launch {
                gitSync.lastCommitForFile(entry.path).let { info ->
                    val gitStatus = if (info != null) GitStatus.Tracked(info) else GitStatus.Untracked
                    localState.update { it.copy(gitStatus = gitStatus) }
                }
            }
            viewModelScope.launch {
                clipboardTimeoutSeconds.collect { seconds ->
                    localState.update { it.copy(clipboardTimeoutSeconds = seconds) }
                }
            }
            viewModelScope.launch {
                unlock.state.collect { unlockState ->
                    if (unlockState !is UnlockState.Decrypted && unlock.decrypted() == null) {
                        clearOtpHint()
                        localState.update {
                            if (it.deletion == EntryDeletion.Confirming) it.copy(deletion = EntryDeletion.Idle) else it
                        }
                    }
                }
            }
        }

        fun onScreenEntered(unlocker: EntryUnlocker) {
            if (initialUnlockStarted) return
            initialUnlockStarted = true
            authenticate(unlocker)
        }

        fun onScreenDisposed(changingConfigurations: Boolean) {
            if (!changingConfigurations) lock()
        }

        fun onLifecycleChanged(resumed: Boolean) {
            unlock.onLifecycleChanged(resumed)
            localState.update { it.copy(resumed = resumed) }
        }

        fun lock() {
            clearOtpHint()
            unlock.lock()
            localState.update {
                if (it.deletion == EntryDeletion.Confirming) it.copy(deletion = EntryDeletion.Idle) else it
            }
        }

        fun authenticate(unlocker: EntryUnlocker) = unlock.decrypt(entry, unlocker)

        fun startEditing() {
            val source = unlockedEntryForWrite() ?: return
            localState.update { it.copy(mode = EntryDetailMode.EditEntry(EntryEditorState.from(entry, source))) }
        }

        fun requestDelete() {
            if (unlockedEntryForWrite() == null) return
            localState.update { it.copy(deletion = EntryDeletion.Confirming) }
        }

        fun cancelDelete() {
            localState.update {
                if (it.deletion == EntryDeletion.Confirming) it.copy(deletion = EntryDeletion.Idle) else it
            }
        }

        fun confirmDelete() {
            if (localState.value.deletion != EntryDeletion.Confirming) return
            val digest = unlockedEntryForWrite()?.ciphertextDigest ?: return
            localState.update { it.copy(deletion = EntryDeletion.Deleting) }
            viewModelScope.launch {
                try {
                    entryWriter.delete(entry, digest)
                    lock()
                    localState.update { it.copy(deletion = EntryDeletion.Deleted) }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    val message =
                        when (error) {
                            is EntrySaveError, is SyncError.EditRejected -> error.message ?: "couldn't delete entry"
                            else -> "couldn't delete entry"
                        }
                    localState.update { it.copy(deletion = EntryDeletion.Failed(message)) }
                }
            }
        }

        private fun unlockedEntryForWrite(): EntryEditSource? {
            val source = unlock.editSource() ?: return null
            val current = localState.value
            if (current.mode != EntryDetailMode.ViewEntry) return null
            if (current.deletion == EntryDeletion.Deleting || current.deletion == EntryDeletion.Deleted) return null
            return source
        }

        fun updateEditorPassword(password: String) = updateEditor { it.updatePassword(password) }

        fun updateEditorCardNumber(number: String) = updateEditor { it.updateCardNumber(number) }

        fun regenerateEditorPassword() = updateEditor { it.regeneratePassword(random) }

        fun updateEditorGenerator(settings: GeneratorSettings) = updateEditor { it.updateGenerator(settings, random) }

        fun updateEditorNotes(notes: String) = updateEditor { it.updateNotes(notes) }

        private fun updateEditor(update: (EntryEditorState) -> EntryEditorState) {
            localState.update { state ->
                val editor = (state.mode as? EntryDetailMode.EditEntry)?.draft ?: return@update state
                if (editor.saving) state else state.copy(mode = EntryDetailMode.EditEntry(update(editor)))
            }
        }

        fun discardEditor() {
            localState.update { state ->
                val mode = state.mode
                if (mode is EntryDetailMode.EditEntry && !mode.draft.saving) state.copy(mode = EntryDetailMode.ViewEntry) else state
            }
        }

        fun copyEditorPassword() {
            val secret =
                (localState.value.mode as? EntryDetailMode.EditEntry)
                    ?.draft
                    ?.secret
                    .orEmpty()
            if (secret.isNotEmpty()) clipboard.copy("password", secret, clipboardTimeoutSeconds.value * 1000L)
        }

        fun saveEditor(unlocker: EntryUnlocker) {
            val editor = (localState.value.mode as? EntryDetailMode.EditEntry)?.draft ?: return
            if (editor.saving || !editor.changed) return
            val validationError = editor.validationError()
            if (validationError != null) {
                updateEditor { it.copy(error = validationError) }
                return
            }
            val plan = editor.plan
            updateEditor { it.copy(saving = true, error = null) }
            viewModelScope.launch {
                try {
                    val saved = entryWriter.save(entry, editor.source, plan.secret, editor.notes, plan.passwordSource)
                    localState.update { it.copy(mode = EntryDetailMode.ViewEntry, gitStatus = GitStatus.Tracked(saved.commit)) }
                    unlock.lock()
                    unlock.decrypt(entry, unlocker)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    val message =
                        when (error) {
                            is EntrySaveError, is SyncError.EditRejected -> error.message
                            else -> "couldn't save entry"
                        }
                    localState.update { it.copy(mode = EntryDetailMode.EditEntry(editor.copy(error = message))) }
                }
            }
        }

        fun toggleReveal() = unlock.toggleReveal()

        fun copySecret() {
            clearOtpHint()
            unlock.copySecret(entry.type.secretLabel)
        }

        fun toggleFieldReveal(index: Int) = unlock.toggleField(index)

        fun copyField(index: Int) {
            clearOtpHint()
            unlock.copyField(index)
        }

        fun copyOtp() {
            val otp = unlock.decrypted()?.credentials?.otp as? Otp.Totp ?: return
            clipboard.copy("otp", otp.code(clock.epochSeconds()), clipboardTimeoutSeconds.value * 1000L)
            unlock.clearCopied()
            localState.update { it.copy(otpCopied = true) }
            otpHintJob?.cancel()
            otpHintJob =
                viewModelScope.launch {
                    delay(1500)
                    localState.update { it.copy(otpCopied = false) }
                }
        }

        private fun clearOtpHint() {
            otpHintJob?.cancel()
            otpHintJob = null
            localState.update { if (it.otpCopied) it.copy(otpCopied = false) else it }
        }
    }
