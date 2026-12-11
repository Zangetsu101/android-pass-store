// SPDX-License-Identifier: GPL-3.0-or-later
package com.zangetsu101.pass.browser.detail

import com.zangetsu101.pass.browser.platform.BrowserClock
import com.zangetsu101.pass.browser.platform.EntryUnlocker
import com.zangetsu101.pass.decryption.DecryptedEntry
import com.zangetsu101.pass.decryption.RawEntry
import com.zangetsu101.pass.keymanagement.session.BiometricAuthException
import com.zangetsu101.pass.keymanagement.session.EndReason
import com.zangetsu101.pass.keymanagement.session.SessionError
import com.zangetsu101.pass.keymanagement.session.SessionOperations
import com.zangetsu101.pass.keymanagement.session.SessionState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

private const val UNLOCK_MILLIS = 60_000L

/**
 * Keeps the decrypted entry in memory for 60 seconds after each decryption.
 * Reveal, copy and OTP actions never extend the deadline. The deadline uses the time since boot,
 * so the entry locks when the user returns after the device sleeps.
 */
internal class EntrySessionGuard(
    private val scope: CoroutineScope,
    private val clock: BrowserClock,
    private val sessionOperations: SessionOperations,
    private val state: MutableStateFlow<EntryDetailUiState>,
) {
    private var decryptJob: Job? = null
    private var autoLockJob: Job? = null
    private var lockDeadline: Long? = null
    private var rawEntry: RawEntry? = null
    private var initialAuthenticationStarted = false

    init {
        scope.launch {
            sessionOperations.sessionState.collect { session ->
                val current = state.value
                if (session is SessionState.Inactive &&
                    current.heldUnlockState is UnlockState.Decrypted &&
                    !(current.showingSavedEntry && session.reason == EndReason.TIMEOUT)
                ) {
                    forget()
                    state.update { it.locked().copy(heldUnlockState = UnlockState.Failed("session ended — unlock again")) }
                }
            }
        }
    }

    fun onScreenEntered(unlocker: EntryUnlocker) {
        lockIfExpired()
        if (initialAuthenticationStarted) return
        initialAuthenticationStarted = true
        authenticate(unlocker)
    }

    fun onLifecycleChanged(resumed: Boolean) {
        val expired = expired()
        if (expired) forget()
        state.update { (if (expired) it.locked() else it).copy(resumed = resumed) }
    }

    fun lock() {
        forget()
        state.update { it.locked() }
    }

    fun lockIfExpired() {
        if (expired()) lock()
    }

    fun decrypted(): UnlockState.Decrypted? {
        lockIfExpired()
        return state.value.heldUnlockState as? UnlockState.Decrypted
    }

    fun rawEntryForWrite(): RawEntry? {
        if (decrypted() == null || sessionOperations.sessionState.value !is SessionState.Active) return null
        return rawEntry
    }

    fun authenticate(unlocker: EntryUnlocker) {
        val current = state.value
        if (current.heldUnlockState !is UnlockState.Idle) return
        state.update { it.copy(heldUnlockState = UnlockState.Decrypting) }
        decryptJob =
            scope.launch {
                try {
                    val decrypted = unlocker.unlock(current.entry)
                    ensureActive()
                    show(decrypted, readOnly = false) { it }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: BiometricAuthException) {
                    state.update { it.copy(heldUnlockState = UnlockState.Idle, showingSavedEntry = false) }
                } catch (e: SessionError.NoActiveSession) {
                    state.update { it.copy(heldUnlockState = UnlockState.Failed("session expired — return to home and unlock")) }
                } catch (e: Exception) {
                    state.update { it.copy(heldUnlockState = UnlockState.Failed(e.message ?: "decryption failed")) }
                }
            }
    }

    fun showSaved(
        saved: DecryptedEntry,
        applySave: (EntryDetailUiState) -> EntryDetailUiState,
    ) {
        val session = sessionOperations.sessionState.value
        if (session !is SessionState.Inactive) {
            show(saved, readOnly = false, applySave)
        } else if (session.reason == EndReason.TIMEOUT) {
            show(saved, readOnly = true, applySave)
        } else {
            forget()
            state.update { applySave(it.locked()) }
        }
    }

    private fun show(
        decrypted: DecryptedEntry,
        readOnly: Boolean,
        apply: (EntryDetailUiState) -> EntryDetailUiState,
    ) {
        autoLockJob?.cancel()
        rawEntry = if (readOnly) null else decrypted.rawEntry
        lockDeadline = clock.elapsedRealtimeMillis() + UNLOCK_MILLIS
        state.update {
            apply(
                it.copy(
                    heldUnlockState = UnlockState.Decrypted(decrypted.credentials, canEdit = rawEntry != null),
                    showingSavedEntry = readOnly,
                ),
            )
        }
        autoLockJob =
            scope.launch {
                delay(UNLOCK_MILLIS)
                lockIfExpired()
            }
    }

    private fun expired(): Boolean {
        val deadline = lockDeadline ?: return false
        return clock.elapsedRealtimeMillis() >= deadline
    }

    private fun forget() {
        decryptJob?.cancel()
        autoLockJob?.cancel()
        lockDeadline = null
        rawEntry = null
    }
}

private fun EntryDetailUiState.locked() =
    copy(
        heldUnlockState = UnlockState.Idle,
        showingSavedEntry = false,
        deletion = if (deletion == EntryDeletion.Confirming) EntryDeletion.Idle else deletion,
    )
