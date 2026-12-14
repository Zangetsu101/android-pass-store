// SPDX-License-Identifier: GPL-3.0-or-later
package com.zangetsu101.pass.addotp

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.zangetsu101.pass.browser.create.EntryPathOptions
import com.zangetsu101.pass.browser.create.entryPathOptions
import com.zangetsu101.pass.browser.detail.AutoLock
import com.zangetsu101.pass.browser.detail.Copied
import com.zangetsu101.pass.browser.detail.UnlockState
import com.zangetsu101.pass.browser.editor.PassCommand
import com.zangetsu101.pass.browser.platform.BrowserClock
import com.zangetsu101.pass.browser.platform.EntryUnlocker
import com.zangetsu101.pass.browser.platform.SecretClipboard
import com.zangetsu101.pass.decryption.Credentials
import com.zangetsu101.pass.decryption.EditableEntry
import com.zangetsu101.pass.decryption.EntryEditSource
import com.zangetsu101.pass.gitsync.SyncError
import com.zangetsu101.pass.keymanagement.session.BiometricAuthException
import com.zangetsu101.pass.keymanagement.session.SessionError
import com.zangetsu101.pass.keymanagement.session.SessionOperations
import com.zangetsu101.pass.keymanagement.session.SessionState
import com.zangetsu101.pass.otp.Otp
import com.zangetsu101.pass.otp.OtpLabel
import com.zangetsu101.pass.otp.OtpProblem
import com.zangetsu101.pass.otp.defaultOtpPath
import com.zangetsu101.pass.otp.otpTargetMatches
import com.zangetsu101.pass.otp.parseOtp
import com.zangetsu101.pass.passstore.EntryPath
import com.zangetsu101.pass.passstore.EntrySaveError
import com.zangetsu101.pass.passstore.EntryWriter
import com.zangetsu101.pass.passstore.InsertPathCheck
import com.zangetsu101.pass.passstore.InsertPathChecker
import com.zangetsu101.pass.passstore.PATH_CHANGED_MESSAGE
import com.zangetsu101.pass.passstore.PassEntry
import com.zangetsu101.pass.passstore.PassStore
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
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

internal sealed interface AddOtpUiState {
    data object Loading : AddOtpUiState

    data class Rejected(
        val reason: String,
        val detail: String,
        val label: OtpLabel?,
        val offerSetUp: Boolean = false,
    ) : AddOtpUiState

    data class Form(
        val otp: Otp.Totp,
        val path: String,
        val target: OtpTarget,
        val otherMatches: List<String> = emptyList(),
        val unlock: TargetUnlock = TargetUnlock.Locked,
        val resumed: Boolean = false,
        val codeCopied: Boolean = false,
        val saving: Boolean = false,
        val error: String? = null,
    ) : AddOtpUiState {
        val decrypted get() = unlock as? TargetUnlock.Decrypted

        /** Hides a decrypted entry while the screen is paused, so the recents screenshot shows no secret. */
        val shownUnlock: TargetUnlock get() = if (decrypted != null && !resumed) TargetUnlock.Locked else unlock

        val replacedOtp: OtpLabel? get() = decrypted?.replacedOtp

        /** The old OTP Line while the replace dialog is open. It is null while the screen is paused. */
        val replaceToConfirm: OtpLabel?
            get() = (shownUnlock as? TargetUnlock.Decrypted)?.takeIf { it.confirmingReplace }?.replacedOtp

        val command: PassCommand
            get() =
                if (target is OtpTarget.Existing) {
                    PassCommand.otpAppend(path, force = replacedOtp != null)
                } else {
                    PassCommand.otpInsert(path.ifEmpty { "…" })
                }

        val lineSummary: String?
            get() =
                when {
                    target == OtpTarget.New -> "1 line · otp only"
                    decrypted == null -> null
                    replacedOtp != null -> "replaces the otp line"
                    else -> "+ 1 otp line"
                }

        val canSave: Boolean
            get() = !saving && (target == OtpTarget.New || (target is OtpTarget.Existing && decrypted != null))

        override fun toString() = "Form(path=$path, target=$target)"
    }

    data class Saved(
        val entry: PassEntry,
        val saved: SavedEntry,
    ) : AddOtpUiState
}

internal sealed interface OtpTarget {
    data object Empty : OtpTarget

    data object New : OtpTarget

    data class Existing(
        val entry: PassEntry,
    ) : OtpTarget

    data class Invalid(
        val message: String,
    ) : OtpTarget
}

internal sealed interface TargetUnlock {
    data object Locked : TargetUnlock

    data object Decrypting : TargetUnlock

    data object NeedsSession : TargetUnlock

    data class Failed(
        val message: String,
    ) : TargetUnlock

    @ConsistentCopyVisibility
    data class Decrypted internal constructor(
        val path: String,
        internal val source: EntryEditSource,
        val view: UnlockState.Decrypted,
        val confirmingReplace: Boolean = false,
    ) : TargetUnlock {
        val credentials: Credentials get() = view.credentials

        val replacedOtp: OtpLabel?
            get() =
                if (source.entry.hasOtp) credentials.otp?.label ?: OtpLabel.None else null

        override fun toString() = "Decrypted($path)"
    }
}

@HiltViewModel(assistedFactory = AddOtpViewModel.Factory::class)
internal class AddOtpViewModel
    @AssistedInject
    constructor(
        @Assisted private val link: String,
        private val savedState: SavedStateHandle,
        private val clipboard: SecretClipboard,
        private val clock: BrowserClock,
        private val passStore: PassStore,
        private val writer: EntryWriter,
        private val pathChecker: InsertPathChecker,
        private val sessionOperations: SessionOperations,
        private val preferences: AppPreferences,
    ) : ViewModel() {
        @AssistedFactory
        interface Factory {
            fun create(link: String): AddOtpViewModel
        }

        private val _state = MutableStateFlow<AddOtpUiState>(AddOtpUiState.Loading)
        val state: StateFlow<AddOtpUiState> = _state.asStateFlow()
        val pathOptions =
            combine(passStore.index, passStore.folders) { entries, folders -> entryPathOptions(entries.filterNot { it.isCard }, folders) }
                .stateIn(viewModelScope, SharingStarted.Eagerly, EntryPathOptions(emptyList(), emptySet()))
        val clipboardTimeoutSeconds = preferences.clipboardTimeoutSeconds.stateIn(viewModelScope, SharingStarted.Eagerly, 45)

        private var matches = emptyList<String>()
        private var decryptJob: Job? = null
        private val autoLock = AutoLock(viewModelScope, clock, ::lockTarget)
        private var resumed = false
        private var copyHintJob: Job? = null

        init {
            viewModelScope.launch { start() }
            viewModelScope.launch {
                sessionOperations.sessionState.collect { session ->
                    if (session !is SessionState.Active) lockTarget()
                }
            }
            viewModelScope.launch {
                passStore.index.collect { updateForm { it.copy(target = targetFor(it.path)) } }
            }
        }

        private suspend fun start() {
            val otp =
                when (val parsed = parseOtp(link)) {
                    is Otp.Totp -> {
                        parsed
                    }

                    is Otp.Invalid -> {
                        _state.value = AddOtpUiState.Rejected(parsed.reason, rejectionDetail(parsed.problem), parsed.label)
                        return
                    }
                }
            if (preferences.remoteUrl.first().isEmpty()) {
                _state.value =
                    AddOtpUiState.Rejected(
                        "set up pass.android first",
                        "there is no password store on this device yet. import your gpg key and clone your store, then open the link again.",
                        otp.label,
                        offerSetUp = true,
                    )
                return
            }
            val entries =
                passStore.index.value.ifEmpty {
                    try {
                        passStore.buildIndex()
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        emptyList()
                    }
                }
            matches = otpTargetMatches(otp.label, entries)
            // The path is not a secret, so it goes into saved state (ADR 0002).
            val path = savedState.get<String>(PATH_KEY) ?: matches.firstOrNull() ?: defaultOtpPath(otp.label)
            _state.value = AddOtpUiState.Form(otp, path, targetFor(path), otherMatches(path), resumed = resumed)
        }

        fun updatePath(value: String) {
            val form = _state.value as? AddOtpUiState.Form ?: return
            if (form.saving) return
            savedState[PATH_KEY] = value
            val keepUnlock = (form.unlock as? TargetUnlock.Decrypted)?.path == value
            if (!keepUnlock) {
                decryptJob?.cancel()
                autoLock.stop()
            }
            updateForm {
                it.copy(
                    path = value,
                    target = targetFor(value),
                    otherMatches = otherMatches(value),
                    unlock = if (keepUnlock) it.unlock else TargetUnlock.Locked,
                    error = null,
                )
            }
        }

        fun decrypt(unlocker: EntryUnlocker) {
            lockIfExpired()
            val form = _state.value as? AddOtpUiState.Form ?: return
            val target = form.target as? OtpTarget.Existing ?: return
            if (form.unlock is TargetUnlock.Decrypting || form.unlock is TargetUnlock.Decrypted) return
            updateForm { it.copy(unlock = TargetUnlock.Decrypting) }
            decryptJob =
                viewModelScope.launch {
                    val unlock =
                        try {
                            val decrypted = unlocker.unlock(target.entry)
                            val raw = decrypted.rawEntry ?: throw IllegalStateException("couldn't read this entry")
                            val source = EntryEditSource(EditableEntry(raw.plaintext), raw.ciphertextDigest)
                            TargetUnlock.Decrypted(form.path, source, UnlockState.Decrypted(decrypted.credentials))
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (_: BiometricAuthException) {
                            TargetUnlock.Locked
                        } catch (_: SessionError.NoActiveSession) {
                            TargetUnlock.NeedsSession
                        } catch (error: Exception) {
                            TargetUnlock.Failed(error.message ?: "decryption failed")
                        }
                    if (_state.value.let { it is AddOtpUiState.Form && it.path == form.path }) {
                        updateForm { it.copy(unlock = unlock) }
                        if (unlock is TargetUnlock.Decrypted) autoLock.start()
                    }
                }
        }

        fun onLifecycleChanged(resumed: Boolean) {
            this.resumed = resumed
            lockIfExpired()
            updateForm { it.copy(resumed = resumed) }
        }

        private fun lockIfExpired() {
            if (autoLock.isExpired) lockTarget()
        }

        private fun lockTarget() {
            autoLock.stop()
            updateForm { if (it.unlock is TargetUnlock.Decrypted) it.copy(unlock = TargetUnlock.Locked) else it }
        }

        fun cancelSession() {
            updateForm { if (it.unlock == TargetUnlock.NeedsSession) it.copy(unlock = TargetUnlock.Locked) else it }
        }

        /** Any web page can open an OTP Link, so the user must confirm before the save replaces an OTP Line. */
        fun save() {
            val form = form() ?: return
            if (!form.canSave) return
            if (form.replacedOtp != null) {
                setConfirmingReplace(true)
            } else {
                write(form)
            }
        }

        fun confirmReplace() {
            lockIfExpired()
            val form = form() ?: return
            if (form.replaceToConfirm != null && form.canSave) write(form)
        }

        fun cancelReplace() = setConfirmingReplace(false)

        private fun setConfirmingReplace(value: Boolean) = updateUnlock { it.copy(confirmingReplace = value) }

        private fun write(form: AddOtpUiState.Form) {
            setConfirmingReplace(false)
            updateForm { it.copy(saving = true, error = null) }
            viewModelScope.launch {
                try {
                    _state.value =
                        when (val target = form.target) {
                            is OtpTarget.Existing -> {
                                val unlock = form.unlock as TargetUnlock.Decrypted
                                AddOtpUiState.Saved(target.entry, writer.addOtp(target.entry, unlock.source, link))
                            }

                            else -> {
                                insert(EntryPath(form.path))
                            }
                        }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    val message =
                        when (error) {
                            is EntrySaveError, is SyncError.EditRejected -> error.message
                            else -> "couldn't save the otp"
                        }
                    updateForm { it.copy(saving = false, error = message) }
                }
            }
        }

        private suspend fun insert(path: EntryPath): AddOtpUiState.Saved {
            when (val check = pathChecker.checkInsertPath(path)) {
                InsertPathCheck.Available -> Unit
                is InsertPathCheck.Existing -> throw EntrySaveError(PATH_CHANGED_MESSAGE)
                is InsertPathCheck.Unavailable -> throw EntrySaveError(check.message)
            }
            val saved = writer.insertOtp(path, link)
            val entry = passStore.readEntry(path.filePath) ?: throw EntrySaveError("otp saved · couldn't open the entry")
            return AddOtpUiState.Saved(entry, saved)
        }

        fun copyCode() {
            val form = _state.value as? AddOtpUiState.Form ?: return
            copy("otp", form.otp.code(clock.epochSeconds()))
            updateForm { it.copy(codeCopied = true) }
            copyHintJob?.cancel()
            copyHintJob =
                viewModelScope.launch {
                    delay(1500)
                    updateForm { it.copy(codeCopied = false) }
                }
        }

        fun toggleReveal() = updateDecrypted { it.toggleSecret() }

        fun toggleFieldReveal(index: Int) = updateDecrypted { it.toggleField(index) }

        fun copySecret() {
            lockIfExpired()
            val form = form() ?: return
            val view = form.decrypted?.view ?: return
            if (view.credentials.secret.isEmpty()) return
            val target = form.target as? OtpTarget.Existing ?: return
            copy(target.entry.type.secretLabel, String(view.credentials.secret))
            updateDecrypted { it.copy(copied = Copied.Secret) }
        }

        fun copyField(index: Int) {
            lockIfExpired()
            val view = form()?.decrypted?.view ?: return
            val field = view.notes.fields.getOrNull(index) ?: return
            copy(field.key, field.value)
            updateDecrypted { it.copy(copied = Copied.Field(index)) }
        }

        private fun copy(
            label: String,
            value: String,
        ) {
            clipboard.copy(label, value, clipboardTimeoutSeconds.value * 1000L)
        }

        private fun form() = _state.value as? AddOtpUiState.Form

        private fun updateDecrypted(update: (UnlockState.Decrypted) -> UnlockState.Decrypted) {
            lockIfExpired()
            updateUnlock { it.copy(view = update(it.view)) }
        }

        private fun updateUnlock(update: (TargetUnlock.Decrypted) -> TargetUnlock.Decrypted) {
            updateForm { form -> form.decrypted?.let { form.copy(unlock = update(it)) } ?: form }
        }

        private fun updateForm(update: (AddOtpUiState.Form) -> AddOtpUiState.Form) {
            _state.update { if (it is AddOtpUiState.Form) update(it) else it }
        }

        private fun otherMatches(path: String) = if (path == matches.firstOrNull()) matches.drop(1) else emptyList()

        private fun targetFor(value: String): OtpTarget {
            if (value.isBlank()) return OtpTarget.Empty
            val path = EntryPath(value)
            path.error?.let { return OtpTarget.Invalid(it) }
            val entry = passStore.index.value.firstOrNull { it.path == path.filePath }
            if (entry?.isCard == true || path.inCardFolder) return OtpTarget.Invalid("a card cannot hold an otp")
            return if (entry != null) OtpTarget.Existing(entry) else OtpTarget.New
        }
    }

private fun rejectionDetail(problem: OtpProblem) =
    when (problem) {
        OtpProblem.Hotp -> "this link is for a counter-based code. pass.android reads only time-based (totp) codes."
        OtpProblem.Malformed -> "pass.android cannot read an otp from this link."
    }

private const val PATH_KEY = "path"
