// SPDX-License-Identifier: GPL-3.0-or-later
package com.zangetsu101.pass.browser.detail

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.zangetsu101.pass.browser.edit.EntryEditorState
import com.zangetsu101.pass.browser.platform.BrowserClock
import com.zangetsu101.pass.browser.platform.EntryUnlocker
import com.zangetsu101.pass.browser.platform.SecretClipboard
import com.zangetsu101.pass.decryption.Credentials
import com.zangetsu101.pass.decryption.EntryNotes
import com.zangetsu101.pass.decryption.RawEntry
import com.zangetsu101.pass.decryption.parseEntryNotes
import com.zangetsu101.pass.generator.GeneratorSettings
import com.zangetsu101.pass.gitsync.FileCommitInfo
import com.zangetsu101.pass.gitsync.GitSync
import com.zangetsu101.pass.gitsync.SyncError
import com.zangetsu101.pass.keymanagement.session.SessionOperations
import com.zangetsu101.pass.otp.Otp
import com.zangetsu101.pass.passstore.EntrySaveError
import com.zangetsu101.pass.passstore.EntryWriter
import com.zangetsu101.pass.passstore.PassEntry
import com.zangetsu101.pass.passstore.SavedEntry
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
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.security.SecureRandom

internal sealed class UnlockState {
    data object Idle : UnlockState()

    data object Decrypting : UnlockState()

    data class Decrypted(
        val credentials: Credentials,
        val secretRevealed: Boolean = false,
        val copied: Copied? = null,
        val canEdit: Boolean = false,
        val revealedFields: Set<Int> = emptySet(),
    ) : UnlockState() {
        val notes: EntryNotes by lazy { parseEntryNotes(credentials.notes) }

        fun toggleSecret() = copy(secretRevealed = !secretRevealed)

        fun toggleField(index: Int) = copy(revealedFields = if (index in revealedFields) revealedFields - index else revealedFields + index)
    }

    data class Failed(
        val message: String,
    ) : UnlockState()
}

/** The name in the entry detail header. After decryption, the Username Line wins over the file name. */
internal fun UnlockState.headerName(entry: PassEntry): String = (this as? UnlockState.Decrypted)?.credentials?.username ?: entry.username

/** The secret that the user copied last from entry detail. Entry detail marks only this one as copied. */
internal sealed interface Copied {
    data object Secret : Copied

    data object OtpCode : Copied

    data class Field(
        val index: Int,
    ) : Copied
}

internal sealed class GitStatus {
    data object Loading : GitStatus()

    data object Untracked : GitStatus()

    data class Tracked(
        val commitInfo: FileCommitInfo,
    ) : GitStatus()
}

internal data class EntryDetailUiState(
    val entry: PassEntry,
    val heldUnlockState: UnlockState = UnlockState.Idle,
    val resumed: Boolean = false,
    val gitStatus: GitStatus = GitStatus.Loading,
    val clipboardTimeoutSeconds: Int = 45,
    val mode: EntryDetailMode = EntryDetailMode.ViewEntry,
    val showingSavedEntry: Boolean = false,
    val deletion: EntryDeletion = EntryDeletion.Idle,
) {
    /** The unlock state to show. It is [UnlockState.Idle] while the screen is paused, so the recents screenshot shows no secret. */
    val unlockState: UnlockState get() = if (resumed) heldUnlockState else UnlockState.Idle
}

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

        private val _state =
            MutableStateFlow(
                EntryDetailUiState(entry),
            )
        val state: StateFlow<EntryDetailUiState> = _state.asStateFlow()

        private val random = SecureRandom()
        private var clipClearJob: Job? = null
        private var otpHintJob: Job? = null
        private val guard = EntrySessionGuard(viewModelScope, clock, sessionOperations, _state)

        init {
            viewModelScope.launch {
                gitSync.lastCommitForFile(entry.path).let { info ->
                    val gitStatus = if (info != null) GitStatus.Tracked(info) else GitStatus.Untracked
                    _state.update { it.copy(gitStatus = gitStatus) }
                }
            }
            viewModelScope.launch {
                appPreferences.clipboardTimeoutSeconds.collect { seconds ->
                    _state.update { it.copy(clipboardTimeoutSeconds = seconds) }
                }
            }
        }

        fun onScreenEntered(unlocker: EntryUnlocker) = guard.onScreenEntered(unlocker)

        /** Shows an entry that another screen saved and decrypted, so the screen asks for no second decrypt. */
        fun showSavedEntry(saved: SavedEntry) = guard.showSavedFirst(saved.entry) { it.copy(gitStatus = GitStatus.Tracked(saved.commit)) }

        fun onScreenDisposed(changingConfigurations: Boolean) {
            if (!changingConfigurations) lock()
        }

        /**
         * A paused screen shows no secret, but keeps the decrypted entry until its deadline.
         * A resumed screen locks at once when the deadline passed while it was paused, such as in deep sleep.
         */
        fun onLifecycleChanged(resumed: Boolean) = guard.onLifecycleChanged(resumed)

        fun lock() {
            otpHintJob?.cancel()
            guard.lock()
        }

        fun authenticate(unlocker: EntryUnlocker) = guard.authenticate(unlocker)

        fun startEditing() {
            val original = unlockedEntryForWrite() ?: return
            _state.update { it.copy(mode = EntryDetailMode.EditEntry(EntryEditorState.from(entry, original))) }
        }

        fun requestDelete() {
            if (unlockedEntryForWrite() == null) return
            _state.update { it.copy(deletion = EntryDeletion.Confirming) }
        }

        fun cancelDelete() {
            _state.update {
                if (it.deletion == EntryDeletion.Confirming) it.copy(deletion = EntryDeletion.Idle) else it
            }
        }

        fun confirmDelete() {
            if (_state.value.deletion != EntryDeletion.Confirming) return
            val digest = unlockedEntryForWrite()?.ciphertextDigest ?: return
            _state.update { it.copy(deletion = EntryDeletion.Deleting) }
            viewModelScope.launch {
                try {
                    entryWriter.delete(entry, digest)
                    lock()
                    _state.update { it.copy(deletion = EntryDeletion.Deleted) }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    val message =
                        when (error) {
                            is EntrySaveError, is SyncError.EditRejected -> error.message ?: "couldn't delete entry"
                            else -> "couldn't delete entry"
                        }
                    _state.update { it.copy(deletion = EntryDeletion.Failed(message)) }
                }
            }
        }

        private fun unlockedEntryForWrite(): RawEntry? {
            val rawEntry = guard.rawEntryForWrite() ?: return null
            val current = _state.value
            if (current.mode != EntryDetailMode.ViewEntry) return null
            if (current.deletion == EntryDeletion.Deleting || current.deletion == EntryDeletion.Deleted) return null
            return rawEntry
        }

        fun updateEditorPassword(password: String) = updateEditor { it.updatePassword(password) }

        fun updateEditorCardNumber(number: String) = updateEditor { it.updateCardNumber(number) }

        fun regenerateEditorPassword() = updateEditor { it.regeneratePassword(random) }

        fun updateEditorGenerator(settings: GeneratorSettings) = updateEditor { it.updateGenerator(settings, random) }

        fun updateEditorNotes(notes: String) = updateEditor { it.updateNotes(notes) }

        private fun updateEditor(update: (EntryEditorState) -> EntryEditorState) {
            _state.update { state ->
                val editor = (state.mode as? EntryDetailMode.EditEntry)?.draft ?: return@update state
                if (editor.saving) state else state.copy(mode = EntryDetailMode.EditEntry(update(editor)))
            }
        }

        fun discardEditor() {
            _state.update { state ->
                val mode = state.mode
                if (mode is EntryDetailMode.EditEntry && !mode.draft.saving) state.copy(mode = EntryDetailMode.ViewEntry) else state
            }
        }

        fun copyEditorPassword() {
            val secret =
                (_state.value.mode as? EntryDetailMode.EditEntry)
                    ?.draft
                    ?.secret
                    .orEmpty()
            if (secret.isNotEmpty()) copyToClipboard("password", secret)
        }

        fun saveEditor() {
            val editor = (_state.value.mode as? EntryDetailMode.EditEntry)?.draft ?: return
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
                    guard.showSaved(saved.entry) {
                        it.copy(mode = EntryDetailMode.ViewEntry, gitStatus = GitStatus.Tracked(saved.commit))
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    val message =
                        when (error) {
                            is EntrySaveError, is SyncError.EditRejected -> error.message
                            else -> "couldn't save entry"
                        }
                    _state.update { it.copy(mode = EntryDetailMode.EditEntry(editor.copy(error = message))) }
                }
            }
        }

        fun toggleReveal() {
            val current = guard.decrypted() ?: return
            updateDecrypted(current.toggleSecret())
        }

        fun copySecret() {
            val current = guard.decrypted() ?: return
            if (current.credentials.secret.isEmpty()) return
            copyToClipboard(entry.type.secretLabel, String(current.credentials.secret))
            updateDecrypted(current.copy(copied = Copied.Secret))
        }

        fun toggleFieldReveal(index: Int) {
            val current = guard.decrypted() ?: return
            updateDecrypted(current.toggleField(index))
        }

        fun copyField(index: Int) {
            val current = guard.decrypted() ?: return
            val field = current.notes.fields.getOrNull(index) ?: return
            copyToClipboard(field.key, field.value)
            updateDecrypted(current.copy(copied = Copied.Field(index)))
        }

        fun copyOtp() {
            val current = guard.decrypted() ?: return
            val otp = current.credentials.otp as? Otp.Totp ?: return
            copyToClipboard("otp", otp.code(clock.epochSeconds()))
            updateDecrypted(current.copy(copied = Copied.OtpCode))
            otpHintJob?.cancel()
            otpHintJob =
                viewModelScope.launch {
                    delay(1500)
                    _state.update { state ->
                        val unlocked = state.heldUnlockState as? UnlockState.Decrypted ?: return@update state
                        if (unlocked.credentials !== current.credentials || unlocked.copied != Copied.OtpCode) return@update state
                        state.copy(heldUnlockState = unlocked.copy(copied = null))
                    }
                }
        }

        private fun updateDecrypted(decrypted: UnlockState.Decrypted) {
            _state.update { it.copy(heldUnlockState = decrypted) }
        }

        private fun copyToClipboard(
            label: String,
            value: String,
        ) {
            val timeoutMillis = _state.value.clipboardTimeoutSeconds * 1000L
            clipboard.copy(label, value, timeoutMillis)
            clipClearJob?.cancel()
            clipClearJob =
                viewModelScope.launch {
                    delay(timeMillis = timeoutMillis)
                    _state.update { state ->
                        val decrypted = state.heldUnlockState as? UnlockState.Decrypted ?: return@update state
                        state.copy(heldUnlockState = decrypted.copy(copied = null))
                    }
                }
        }
    }
