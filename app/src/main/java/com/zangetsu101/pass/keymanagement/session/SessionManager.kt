// SPDX-License-Identifier: GPL-3.0-or-later
package com.zangetsu101.pass.keymanagement.session

import android.security.keystore.KeyPermanentlyInvalidatedException
import androidx.fragment.app.FragmentActivity
import com.zangetsu101.pass.di.AppBackgroundScope
import com.zangetsu101.pass.keymanagement.crypto.BiometricCryptoStore
import com.zangetsu101.pass.preferences.AppPreferences
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import java.time.Clock
import javax.inject.Inject
import javax.inject.Named
import javax.inject.Singleton

@Singleton
class SessionManager
    @Inject
    constructor(
        private val keyStore: BiometricCryptoStore,
        private val biometricPrompter: BiometricPrompter,
        private val sessionTimer: SessionTimer,
        private val sessionAlarm: SessionAlarm,
        private val bootTime: BootTime,
        private val appPreferences: AppPreferences,
        private val clock: Clock,
        @AppBackgroundScope private val scope: CoroutineScope,
        @Named("IoDispatcher") private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    ) : SessionOperations {
        private var timeoutJob: Job? = null

        private val _sessionState = MutableStateFlow<SessionState>(SessionState.Inactive(EndReason.MANUAL))
        override val sessionState: StateFlow<SessionState> = _sessionState.asStateFlow()

        init {
            val lastTouched = runBlocking { appPreferences.sessionLastTouched.first() }
            if (lastTouched != -1L && keyStore.exists()) resumeSession(lastTouched)

            scope.launch {
                appPreferences.sessionTimeoutMinutes.distinctUntilChanged().drop(1).collect {
                    if (sessionState.value is SessionState.Active) endSession(EndReason.TIMEOUT_CHANGED)
                }
            }
        }

        /** The timer is a foreground service, and a stop just after its start crashes the app. */
        private fun resumeSession(lastTouched: Long) {
            // Not BOOT_COMPLETED: Android 15 also sends it when the user opens the app after a force stop.
            if (lastTouched < bootTime.millis()) {
                endSession(EndReason.MANUAL)
                return
            }
            val timeoutMs = runBlocking { timeoutMs() }
            val remainingMs = timeoutMs - (clock.millis() - lastTouched)
            if (timeoutMs > 0L && remainingMs <= 0L) {
                endSession(EndReason.TIMEOUT)
                return
            }
            _sessionState.value = SessionState.Active
            sessionTimer.start()
            if (timeoutMs > 0L) startTimeout(remainingMs)
        }

        override suspend fun createSession(passphrase: String) {
            withContext(ioDispatcher) {
                if (passphrase.toByteArray(Charsets.UTF_8).size > keyStore.maxBytes) {
                    throw SessionError.PassphraseTooLong()
                }
                val timeoutMinutes = appPreferences.sessionTimeoutMinutes.first()
                keyStore.store(
                    data = passphrase.toByteArray(Charsets.UTF_8),
                    preferStrongBox = timeoutMinutes == 0,
                )
                appPreferences.setSessionLastTouched(clock.millis())
            }
            _sessionState.value = SessionState.Active
            touchSession()
        }

        override fun endSession(reason: EndReason) {
            timeoutJob?.cancel()
            sessionAlarm.cancel()
            keyStore.delete()
            _sessionState.value = SessionState.Inactive(reason)
            sessionTimer.stop()
        }

        override fun touchSession() {
            sessionTimer.start()
            timeoutJob?.cancel()
            scope.launch {
                val timeoutMs = timeoutMs()
                if (timeoutMs <= 0L) return@launch
                appPreferences.setSessionLastTouched(clock.millis())
                startTimeout(timeoutMs)
            }
        }

        private suspend fun timeoutMs() = appPreferences.sessionTimeoutMinutes.first() * 60_000L

        private fun startTimeout(delayMs: Long) {
            timeoutJob?.cancel()
            // delay() pauses during deep sleep; the alarm ends the session on wall-clock time.
            sessionAlarm.schedule(clock.millis() + delayMs)
            timeoutJob =
                scope.launch {
                    delay(timeMillis = delayMs)
                    endSession(EndReason.TIMEOUT)
                }
        }

        override suspend fun getPassphrase(activity: FragmentActivity): String {
            if (_sessionState.value !is SessionState.Active) throw SessionError.NoActiveSession()
            val cipher =
                withContext(ioDispatcher) {
                    try {
                        keyStore.getDecryptCipher()
                    } catch (e: KeyPermanentlyInvalidatedException) {
                        endSession(EndReason.BIOMETRIC_CHANGED)
                        throw SessionError.NoActiveSession()
                    }
                }
            val authenticatedCipher =
                withContext(Dispatchers.Main) {
                    biometricPrompter.prompt(activity, cipher)
                }
            val passphrase =
                withContext(ioDispatcher) {
                    String(keyStore.get(authenticatedCipher), Charsets.UTF_8)
                }
            touchSession()
            return passphrase
        }
    }
