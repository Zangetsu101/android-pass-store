// SPDX-License-Identifier: GPL-3.0-or-later
package com.zangetsu101.pass.addotp

import android.content.Context
import android.os.SystemClock
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.zangetsu101.pass.browser.Copied
import com.zangetsu101.pass.browser.EntryPathChecker
import com.zangetsu101.pass.browser.InsertPathCheck
import com.zangetsu101.pass.browser.PassCommand
import com.zangetsu101.pass.browser.UnlockState
import com.zangetsu101.pass.browser.copySecretToClipboard
import com.zangetsu101.pass.browser.type
import com.zangetsu101.pass.decryption.Credentials
import com.zangetsu101.pass.decryption.Decryption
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
import com.zangetsu101.pass.passstore.PATH_CHANGED_MESSAGE
import com.zangetsu101.pass.passstore.PassEntry
import com.zangetsu101.pass.passstore.PassStore
import com.zangetsu101.pass.passstore.SavedEntry
import com.zangetsu101.pass.preferences.AppPreferences
import dagger.assisted.Assisted
import dagger.assisted.AssistedFactory
import dagger.assisted.AssistedInject
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

internal sealed interface AddOtpUiState {
    data object Loading : AddOtpUiState

    /** A link that pass cannot save. [label] comes from the link and is never secret. */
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
        val codeCopied: Boolean = false,
        val saving: Boolean = false,
        val error: String? = null,
    ) : AddOtpUiState {
        private val decrypted get() = unlock as? TargetUnlock.Decrypted

        val replacedOtp: OtpLabel? get() = decrypted?.replacedOtp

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

/** What the path in the form points at. */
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

/** The decrypt of an existing target. Only a decrypted entry can take the otp. */
internal sealed interface TargetUnlock {
    data object Locked : TargetUnlock

    data object Decrypting : TargetUnlock

    /** The decrypt needs a session. The screen asks for the passphrase and then decrypts again. */
    data object NeedsSession : TargetUnlock

    data class Failed(
        val message: String,
    ) : TargetUnlock

    @ConsistentCopyVisibility
    data class Decrypted internal constructor(
        val path: String,
        internal val source: EntryEditSource,
        val view: UnlockState.Decrypted,
    ) : TargetUnlock {
        val credentials: Credentials get() = view.credentials

        /** The label of the OTP Line that the save replaces, or null when the entry has none. */
        val replacedOtp: OtpLabel?
            get() =
                if (!source.entry.hasOtp) {
                    null
                } else {
                    when (val otp = credentials.otp) {
                        is Otp.Totp -> otp.label
                        is Otp.Invalid -> otp.label
                        null -> null
                    } ?: OtpLabel(null, null)
                }

        override fun toString() = "Decrypted($path)"
    }
}

/** The add otp screen: it saves the OTP Line of an OTP Link to an entry, or makes an OTP-only Entry. */
@HiltViewModel(assistedFactory = AddOtpViewModel.Factory::class)
internal class AddOtpViewModel
    @AssistedInject
    constructor(
        @Assisted private val link: String,
        private val savedState: SavedStateHandle,
        @ApplicationContext private val context: Context,
        private val passStore: PassStore,
        private val decryption: Decryption,
        private val writer: EntryWriter,
        private val pathChecker: EntryPathChecker,
        private val sessionOperations: SessionOperations,
        private val preferences: AppPreferences,
    ) : ViewModel() {
        @AssistedFactory
        interface Factory {
            fun create(link: String): AddOtpViewModel
        }

        private val _state = MutableStateFlow<AddOtpUiState>(AddOtpUiState.Loading)
        val state: StateFlow<AddOtpUiState> = _state.asStateFlow()
        val entries = passStore.index
        val folders = passStore.folders
        val clipboardTimeoutSeconds = preferences.clipboardTimeoutSeconds.stateIn(viewModelScope, SharingStarted.Eagerly, 45)

        private var matches = emptyList<String>()
        private var decryptJob: Job? = null
        private var autoLockJob: Job? = null
        private var lockDeadline: Long? = null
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
            _state.value = AddOtpUiState.Form(otp, path, targetFor(path), otherMatches(path))
        }

        fun updatePath(value: String) {
            val form = _state.value as? AddOtpUiState.Form ?: return
            if (form.saving) return
            savedState[PATH_KEY] = value
            val keepUnlock = (form.unlock as? TargetUnlock.Decrypted)?.path == value
            if (!keepUnlock) {
                decryptJob?.cancel()
                autoLockJob?.cancel()
                lockDeadline = null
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

        fun decrypt(activity: FragmentActivity) {
            refreshLock()
            val form = _state.value as? AddOtpUiState.Form ?: return
            val target = form.target as? OtpTarget.Existing ?: return
            if (form.unlock is TargetUnlock.Decrypting || form.unlock is TargetUnlock.Decrypted) return
            updateForm { it.copy(unlock = TargetUnlock.Decrypting) }
            decryptJob =
                viewModelScope.launch {
                    val unlock =
                        try {
                            val decrypted = decryption.decryptForEntryDetail(target.entry, activity)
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
                        if (unlock is TargetUnlock.Decrypted) startLockTimer()
                    }
                }
        }

        /** True while the decrypted entry is younger than a minute. It never moves the deadline. */
        fun hasUnexpiredDetails(): Boolean {
            val deadline = lockDeadline ?: return false
            return SystemClock.elapsedRealtime() < deadline
        }

        /** Locks the decrypted entry when its minute is over, for example after the app was in the background. */
        fun refreshLock() {
            val deadline = lockDeadline ?: return
            if (SystemClock.elapsedRealtime() >= deadline) lockTarget()
        }

        private fun startLockTimer() {
            autoLockJob?.cancel()
            lockDeadline = SystemClock.elapsedRealtime() + LOCK_AFTER_MILLIS
            autoLockJob =
                viewModelScope.launch {
                    delay(LOCK_AFTER_MILLIS)
                    refreshLock()
                }
        }

        private fun lockTarget() {
            autoLockJob?.cancel()
            lockDeadline = null
            updateForm { if (it.unlock is TargetUnlock.Decrypted) it.copy(unlock = TargetUnlock.Locked) else it }
        }

        fun cancelSession() {
            updateForm { if (it.unlock == TargetUnlock.NeedsSession) it.copy(unlock = TargetUnlock.Locked) else it }
        }

        fun save() {
            val form = _state.value as? AddOtpUiState.Form ?: return
            if (!form.canSave) return
            updateForm { it.copy(saving = true, error = null) }
            viewModelScope.launch {
                try {
                    val saved =
                        when (val target = form.target) {
                            is OtpTarget.Existing -> {
                                val unlock = form.unlock as TargetUnlock.Decrypted
                                target.entry to writer.addOtp(target.entry, unlock.source, link)
                            }

                            else -> {
                                insert(EntryPath(form.path))
                            }
                        }
                    _state.value = AddOtpUiState.Saved(saved.first, saved.second)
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

        private suspend fun insert(path: EntryPath): Pair<PassEntry, SavedEntry> {
            when (val check = pathChecker.check(path)) {
                InsertPathCheck.Available -> Unit
                is InsertPathCheck.Existing -> throw EntrySaveError(PATH_CHANGED_MESSAGE)
                is InsertPathCheck.Unavailable -> throw EntrySaveError(check.message)
            }
            val saved = writer.insertOtp(path, link)
            val entry =
                passStore.index.value.firstOrNull { it.path == path.filePath }
                    ?: passStore.readEntry(path.filePath)
                    ?: throw EntrySaveError("otp saved · couldn't open the entry")
            return entry to saved
        }

        fun copyCode() {
            val form = _state.value as? AddOtpUiState.Form ?: return
            copy("otp", form.otp.code(System.currentTimeMillis() / 1000))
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
            refreshLock()
            val view = (form()?.unlock as? TargetUnlock.Decrypted)?.view ?: return
            if (view.credentials.secret.isEmpty()) return
            val target = form()?.target as? OtpTarget.Existing ?: return
            copy(target.entry.type.secretLabel, String(view.credentials.secret))
            updateDecrypted { it.copy(copied = Copied.Secret) }
        }

        fun copyField(index: Int) {
            refreshLock()
            val view = (form()?.unlock as? TargetUnlock.Decrypted)?.view ?: return
            val field = view.notes.fields.getOrNull(index) ?: return
            copy(field.key, field.value)
            updateDecrypted { it.copy(copied = Copied.Field(index)) }
        }

        private fun copy(
            label: String,
            value: String,
        ) {
            copySecretToClipboard(context, label, value, clipboardTimeoutSeconds.value * 1000L)
        }

        private fun form() = _state.value as? AddOtpUiState.Form

        private fun updateDecrypted(update: (UnlockState.Decrypted) -> UnlockState.Decrypted) {
            refreshLock()
            updateForm { form ->
                val unlock = form.unlock as? TargetUnlock.Decrypted ?: return@updateForm form
                form.copy(unlock = unlock.copy(view = update(unlock.view)))
            }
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
private const val LOCK_AFTER_MILLIS = 60_000L
