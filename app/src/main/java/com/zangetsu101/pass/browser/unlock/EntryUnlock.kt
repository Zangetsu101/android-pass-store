// SPDX-License-Identifier: GPL-3.0-or-later
package com.zangetsu101.pass.browser.unlock

import com.zangetsu101.pass.browser.platform.BrowserClock
import com.zangetsu101.pass.browser.platform.EntryUnlocker
import com.zangetsu101.pass.browser.platform.SecretClipboard
import com.zangetsu101.pass.decryption.EditableEntry
import com.zangetsu101.pass.decryption.EntryEditSource
import com.zangetsu101.pass.keymanagement.session.BiometricAuthException
import com.zangetsu101.pass.keymanagement.session.SessionError
import com.zangetsu101.pass.keymanagement.session.SessionOperations
import com.zangetsu101.pass.keymanagement.session.SessionState
import com.zangetsu101.pass.passstore.PassEntry
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalForInheritanceCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Owns one Unlocked Entry: decryption, Auto-lock, pause hiding, reveal and copy actions, and write source.
 * Reveal and copy actions never extend the Auto-lock deadline.
 */
internal class EntryUnlock(
    private val scope: CoroutineScope,
    private val clock: BrowserClock,
    private val sessionOperations: SessionOperations,
    private val clipboard: SecretClipboard,
    private val clipboardTimeoutSeconds: StateFlow<Int>,
) {
    private val _state = MutableStateFlow<UnlockState>(UnlockState.Idle)
    val state: StateFlow<UnlockState> = _state.asStateFlow()

    private val autoLock = AutoLock(scope, clock, ::lock)
    private var held: UnlockState = UnlockState.Idle
    private var resumed: Boolean = false
    private var decryptJob: Job? = null
    private var decryptingPath: String? = null
    private var clipClearJob: Job? = null
    private var source: EntryEditSource? = null

    init {
        scope.launch {
            sessionOperations.sessionState.collect { session ->
                if (session !is SessionState.Active && held is UnlockState.Decrypted) {
                    lock()
                }
            }
        }
    }

    fun decrypt(
        entry: PassEntry,
        unlocker: EntryUnlocker,
    ) {
        lockIfExpired()
        if (held is UnlockState.Decrypting && decryptingPath == entry.path) return
        if ((held as? UnlockState.Decrypted)?.path == entry.path) return
        forget()
        decryptingPath = entry.path
        held = UnlockState.Decrypting
        publish()
        decryptJob =
            scope.launch {
                try {
                    val decrypted = unlocker.unlock(entry)
                    ensureActive()
                    val raw = decrypted.rawEntry
                    source = EntryEditSource(EditableEntry(raw.plaintext), raw.ciphertextDigest)
                    decryptingPath = null
                    autoLock.start()
                    held = UnlockState.Decrypted(entry.path, decrypted.credentials)
                    publish()
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: BiometricAuthException) {
                    if (!isActive) return@launch
                    decryptingPath = null
                    held = UnlockState.Idle
                    publish()
                } catch (_: SessionError.NoActiveSession) {
                    if (!isActive) return@launch
                    decryptingPath = null
                    held = UnlockState.NeedsSession
                    publish()
                } catch (error: Exception) {
                    if (!isActive) return@launch
                    decryptingPath = null
                    held = UnlockState.Failed(error.message ?: "decryption failed")
                    publish()
                }
            }
    }

    fun lock() {
        forget()
        held = UnlockState.Idle
        publish()
    }

    fun onLifecycleChanged(resumed: Boolean) {
        if (autoLock.isExpired) {
            forget()
            held = UnlockState.Idle
        }
        this.resumed = resumed
        publish()
    }

    fun editSource(): EntryEditSource? {
        lockIfExpired()
        return source
    }

    fun decrypted(): UnlockState.Decrypted? {
        lockIfExpired()
        return held as? UnlockState.Decrypted
    }

    fun clearCopied() {
        clipClearJob?.cancel()
        clipClearJob = null
        val current = decrypted() ?: return
        if (current.copied != null) {
            held = current.copy(copied = null)
            publish()
        }
    }

    fun toggleReveal() {
        val current = decrypted() ?: return
        held = current.toggleSecret()
        publish()
    }

    fun toggleField(index: Int) {
        val current = decrypted() ?: return
        held = current.toggleField(index)
        publish()
    }

    fun copySecret(label: String) {
        val current = decrypted() ?: return
        if (current.credentials.secret.isEmpty()) return
        copy(current, label, String(current.credentials.secret), Copied.Secret)
    }

    fun copyField(index: Int) {
        val current = decrypted() ?: return
        val field = current.notes.fields.getOrNull(index) ?: return
        copy(current, field.key, field.value, Copied.Field(index))
    }

    private fun copy(
        current: UnlockState.Decrypted,
        label: String,
        value: String,
        mark: Copied,
    ) {
        val timeoutMillis = clipboardTimeoutSeconds.value * 1000L
        clipboard.copy(label, value, timeoutMillis)
        held = current.copy(copied = mark)
        publish()
        clipClearJob?.cancel()
        clipClearJob =
            scope.launch {
                delay(timeoutMillis)
                val unlocked = held as? UnlockState.Decrypted ?: return@launch
                if (unlocked.copied == mark) {
                    held = unlocked.copy(copied = null)
                    publish()
                }
            }
    }

    private fun lockIfExpired() {
        if (autoLock.isExpired) lock()
    }

    private fun forget() {
        decryptJob?.cancel()
        decryptJob = null
        decryptingPath = null
        autoLock.stop()
        clipClearJob?.cancel()
        clipClearJob = null
        source = null
    }

    private fun publish() {
        _state.value = if (resumed) held else UnlockState.Idle
    }
}

/** Combines two [StateFlow]s so [StateFlow.value] is always current without waiting for a dispatcher hop. */
@OptIn(ExperimentalForInheritanceCoroutinesApi::class)
internal fun <A, B, R> combineState(
    a: StateFlow<A>,
    b: StateFlow<B>,
    transform: (A, B) -> R,
): StateFlow<R> =
    object : StateFlow<R> {
        override val value: R get() = transform(a.value, b.value)
        override val replayCache: List<R> get() = listOf(value)

        override suspend fun collect(collector: FlowCollector<R>): Nothing {
            combine(a, b, transform).distinctUntilChanged().collect(collector)
            awaitCancellation()
        }
    }
