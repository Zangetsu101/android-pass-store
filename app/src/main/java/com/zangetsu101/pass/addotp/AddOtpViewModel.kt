// SPDX-License-Identifier: GPL-3.0-or-later
package com.zangetsu101.pass.addotp

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.zangetsu101.pass.browser.create.EntryPathOptions
import com.zangetsu101.pass.browser.create.entryPathOptions
import com.zangetsu101.pass.browser.editor.PassCommand
import com.zangetsu101.pass.browser.platform.BrowserClock
import com.zangetsu101.pass.browser.platform.EntryUnlocker
import com.zangetsu101.pass.browser.platform.SecretClipboard
import com.zangetsu101.pass.browser.unlock.EntryUnlock
import com.zangetsu101.pass.browser.unlock.UnlockState
import com.zangetsu101.pass.browser.unlock.combineState
import com.zangetsu101.pass.decryption.EntryEditSource
import com.zangetsu101.pass.gitsync.SyncError
import com.zangetsu101.pass.keymanagement.session.SessionOperations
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
        val unlock: UnlockState = UnlockState.Idle,
        val confirmingReplace: Boolean = false,
        val codeCopied: Boolean = false,
        val saving: Boolean = false,
        val error: String? = null,
    ) : AddOtpUiState {
        val decrypted get() = unlock as? UnlockState.Decrypted

        val replacedOtp: OtpLabel?
            get() = decrypted?.credentials?.otp?.let { it.label ?: OtpLabel.None }

        /** The old OTP Line while the replace dialog is open. It is null while the screen is paused or locked. */
        val replaceToConfirm: OtpLabel?
            get() = if (confirmingReplace) replacedOtp else null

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

        val pathOptions =
            combine(passStore.index, passStore.folders) { entries, folders -> entryPathOptions(entries.filterNot { it.isCard }, folders) }
                .stateIn(viewModelScope, SharingStarted.Eagerly, EntryPathOptions(emptyList(), emptySet()))
        val clipboardTimeoutSeconds = preferences.clipboardTimeoutSeconds.stateIn(viewModelScope, SharingStarted.Eagerly, 45)

        private val unlock = EntryUnlock(viewModelScope, clock, sessionOperations, clipboard, clipboardTimeoutSeconds)
        private val localState = MutableStateFlow<AddOtpUiState>(AddOtpUiState.Loading)
        val state: StateFlow<AddOtpUiState> =
            combineState(localState, unlock.state) { ui, unlockState ->
                if (ui is AddOtpUiState.Form) {
                    ui.copy(
                        unlock = unlockState,
                        confirmingReplace = ui.confirmingReplace && unlockState is UnlockState.Decrypted,
                    )
                } else {
                    ui
                }
            }

        private var matches = emptyList<String>()
        private var copyHintJob: Job? = null

        init {
            viewModelScope.launch { start() }
            viewModelScope.launch {
                unlock.state.collect { unlockState ->
                    if (unlockState !is UnlockState.Decrypted && unlock.decrypted() == null) {
                        updateForm { if (it.confirmingReplace) it.copy(confirmingReplace = false) else it }
                    }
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
                        localState.value = AddOtpUiState.Rejected(parsed.reason, rejectionDetail(parsed.problem), parsed.label)
                        return
                    }
                }
            if (preferences.remoteUrl.first().isEmpty()) {
                localState.value =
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
            localState.value = AddOtpUiState.Form(otp, path, targetFor(path), otherMatches(path))
        }

        fun updatePath(value: String) {
            val form = localState.value as? AddOtpUiState.Form ?: return
            if (form.saving) return
            savedState[PATH_KEY] = value
            val target = targetFor(value)
            val keepUnlock = (target as? OtpTarget.Existing)?.entry?.path == unlock.decrypted()?.path
            if (!keepUnlock) unlock.lock()
            updateForm {
                it.copy(
                    path = value,
                    target = target,
                    otherMatches = otherMatches(value),
                    confirmingReplace = if (keepUnlock) it.confirmingReplace else false,
                    error = null,
                )
            }
        }

        fun decrypt(unlocker: EntryUnlocker) {
            val form = localState.value as? AddOtpUiState.Form ?: return
            val target = form.target as? OtpTarget.Existing ?: return
            unlock.decrypt(target.entry, unlocker)
        }

        fun onLifecycleChanged(resumed: Boolean) = unlock.onLifecycleChanged(resumed)

        fun lock() = unlock.lock()

        /** Any web page can open an OTP Link, so the user must confirm before the save replaces an OTP Line. */
        fun save() {
            val form = form() ?: return
            if (!form.canSave) return
            if (form.target is OtpTarget.Existing) {
                val source = unlock.editSource() ?: return
                if (form.replacedOtp != null) {
                    setConfirmingReplace(true)
                } else {
                    write(form, source)
                }
            } else {
                write(form, source = null)
            }
        }

        fun confirmReplace() {
            val form = form() ?: return
            if (form.replaceToConfirm == null || !form.canSave) return
            val source = unlock.editSource() ?: return
            write(form, source)
        }

        fun cancelReplace() = setConfirmingReplace(false)

        private fun setConfirmingReplace(value: Boolean) = updateForm { it.copy(confirmingReplace = value) }

        private fun write(
            form: AddOtpUiState.Form,
            source: EntryEditSource?,
        ) {
            updateForm { it.copy(confirmingReplace = false, saving = true, error = null) }
            viewModelScope.launch {
                try {
                    localState.value =
                        when (val target = form.target) {
                            is OtpTarget.Existing -> {
                                writer.addOtp(target.entry, checkNotNull(source), link)
                                AddOtpUiState.Saved(target.entry)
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
            writer.insertOtp(path, link)
            val entry = passStore.readEntry(path.filePath) ?: throw EntrySaveError("otp saved · couldn't open the entry")
            return AddOtpUiState.Saved(entry)
        }

        fun copyCode() {
            val form = localState.value as? AddOtpUiState.Form ?: return
            clipboard.copy("otp", form.otp.code(clock.epochSeconds()), clipboardTimeoutSeconds.value * 1000L)
            updateForm { it.copy(codeCopied = true) }
            copyHintJob?.cancel()
            copyHintJob =
                viewModelScope.launch {
                    delay(1500)
                    updateForm { it.copy(codeCopied = false) }
                }
        }

        fun toggleReveal() = unlock.toggleReveal()

        fun toggleFieldReveal(index: Int) = unlock.toggleField(index)

        fun copySecret() {
            val target = (localState.value as? AddOtpUiState.Form)?.target as? OtpTarget.Existing ?: return
            unlock.copySecret(target.entry.type.secretLabel)
        }

        fun copyField(index: Int) = unlock.copyField(index)

        private fun form() = state.value as? AddOtpUiState.Form

        private fun updateForm(update: (AddOtpUiState.Form) -> AddOtpUiState.Form) {
            localState.update { if (it is AddOtpUiState.Form) update(it) else it }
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
