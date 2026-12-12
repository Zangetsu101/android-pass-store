// SPDX-License-Identifier: GPL-3.0-or-later
package com.zangetsu101.pass.keymanagement.session

import android.security.keystore.KeyPermanentlyInvalidatedException
import app.cash.turbine.test
import com.zangetsu101.pass.keymanagement.crypto.BiometricCryptoStore
import com.zangetsu101.pass.preferences.AppPreferences
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource

@OptIn(ExperimentalCoroutinesApi::class)
class SessionManagerTest {
    private val testScheduler = TestCoroutineScheduler()
    private val testDispatcher = StandardTestDispatcher(testScheduler)
    private val testScope = TestScope(testDispatcher)

    private val keyStore: BiometricCryptoStore = mockk(relaxed = true)
    private val biometricPrompter: BiometricPrompter = mockk()
    private val sessionTimer: SessionTimer = mockk(relaxed = true)
    private val sessionAlarm: SessionAlarm = mockk(relaxed = true)
    private val appPreferences: AppPreferences = mockk(relaxed = true)

    private fun buildManager(): SessionManager =
        SessionManager(
            keyStore = keyStore,
            biometricPrompter = biometricPrompter,
            sessionTimer = sessionTimer,
            sessionAlarm = sessionAlarm,
            appPreferences = appPreferences,
            scope = testScope,
            ioDispatcher = testDispatcher,
        )

    @BeforeEach
    fun setUp() {
        every { appPreferences.sessionLastTouched } returns flowOf(-1L)
        every { appPreferences.sessionTimeoutMinutes } returns flowOf(5)
        every { keyStore.maxBytes } returns 190
    }

    @AfterEach
    fun tearDown() {
        testScope.cancel()
    }

    @Test
    fun `init with recent lastTouched and hasSession emits Active`() =
        testScope.runTest {
            val lastTouched = System.currentTimeMillis() - 60_000L
            every { appPreferences.sessionLastTouched } returns flowOf(lastTouched)
            every { keyStore.exists() } returns true

            val manager = buildManager()

            manager.sessionState.test {
                assertEquals(SessionState.Active, awaitItem())
                cancelAndIgnoreRemainingEvents()
            }
        }

    @Test
    fun `init with elapsed greater than timeout emits Inactive TIMEOUT`() =
        testScope.runTest {
            val timeoutMs = 5 * 60_000L
            val lastTouched = System.currentTimeMillis() - timeoutMs - 1_000L
            every { appPreferences.sessionLastTouched } returns flowOf(lastTouched)
            every { keyStore.exists() } returns true

            val manager = buildManager()

            manager.sessionState.test {
                assertEquals(SessionState.Active, awaitItem())
                advanceUntilIdle()
                assertEquals(SessionState.Inactive(EndReason.TIMEOUT), awaitItem())
                cancelAndIgnoreRemainingEvents()
            }
        }

    @Test
    fun `init with no session stays Inactive MANUAL`() =
        testScope.runTest {
            val manager = buildManager()

            manager.sessionState.test {
                assertEquals(SessionState.Inactive(EndReason.MANUAL), awaitItem())
                expectNoEvents()
                cancelAndIgnoreRemainingEvents()
            }
        }

    @ParameterizedTest
    @CsvSource("190, 189", "190, 190", "64, 63", "64, 64")
    fun `createSession accepts a passphrase up to keyStore maxBytes`(
        maxBytes: Int,
        passphraseBytes: Int,
    ) = testScope.runTest {
        every { keyStore.maxBytes } returns maxBytes
        val manager = buildManager()

        manager.createSession("a".repeat(passphraseBytes))

        assertEquals(SessionState.Active, manager.sessionState.value)
    }

    @ParameterizedTest
    @CsvSource("190, 191", "64, 65")
    fun `createSession rejects a passphrase over keyStore maxBytes with PassphraseTooLong`(
        maxBytes: Int,
        passphraseBytes: Int,
    ) = testScope.runTest {
        every { keyStore.maxBytes } returns maxBytes
        val manager = buildManager()

        manager.sessionState.test {
            assertEquals(SessionState.Inactive(EndReason.MANUAL), awaitItem())

            assertThrows<SessionError.PassphraseTooLong> { manager.createSession("a".repeat(passphraseBytes)) }

            expectNoEvents()
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `createSession stores the passphrase and emits Active`() =
        testScope.runTest {
            val manager = buildManager()

            manager.sessionState.test {
                assertEquals(SessionState.Inactive(EndReason.MANUAL), awaitItem())

                manager.createSession("mypassphrase")
                assertEquals(SessionState.Active, awaitItem())

                cancelAndIgnoreRemainingEvents()
            }

            verify { keyStore.store("mypassphrase".toByteArray(), false) }
        }

    @Test
    fun `endSession MANUAL on an active session emits Inactive MANUAL and deletes from keyStore`() =
        testScope.runTest {
            val manager = buildManager()

            manager.sessionState.test {
                assertEquals(SessionState.Inactive(EndReason.MANUAL), awaitItem())
                manager.createSession("mypassphrase")
                assertEquals(SessionState.Active, awaitItem())

                manager.endSession(EndReason.MANUAL)

                assertEquals(SessionState.Inactive(EndReason.MANUAL), awaitItem())
                cancelAndIgnoreRemainingEvents()
            }

            verify { keyStore.delete() }
        }

    @Test
    fun `an active session ends with TIMEOUT when the timeout passes`() =
        testScope.runTest {
            val manager = buildManager()

            manager.sessionState.test {
                assertEquals(SessionState.Inactive(EndReason.MANUAL), awaitItem())

                manager.createSession("mypassphrase")
                assertEquals(SessionState.Active, awaitItem())

                advanceTimeBy(delayTimeMillis = 5 * 60_000L + 1)
                assertEquals(SessionState.Inactive(EndReason.TIMEOUT), awaitItem())

                cancelAndIgnoreRemainingEvents()
            }
        }

    @Test
    fun `touchSession at 4 minutes moves a 5 minute timeout to 9 minutes`() =
        testScope.runTest {
            val fourMinutes = 240_000L
            val oneMinuteAndOneMs = 60_001L
            val manager = buildManager()

            manager.sessionState.test {
                assertEquals(SessionState.Inactive(EndReason.MANUAL), awaitItem())

                manager.createSession("mypassphrase")
                runCurrent()
                assertEquals(SessionState.Active, awaitItem())

                advanceTimeBy(delayTimeMillis = fourMinutes)
                manager.touchSession()
                runCurrent()

                advanceTimeBy(delayTimeMillis = oneMinuteAndOneMs)
                expectNoEvents()

                advanceTimeBy(delayTimeMillis = fourMinutes)
                assertEquals(SessionState.Inactive(EndReason.TIMEOUT), awaitItem())

                cancelAndIgnoreRemainingEvents()
            }
        }

    // delay() pauses in deep sleep, so the alarm must use wall-clock time.
    @Test
    fun `createSession schedules session alarm at now plus timeout`() =
        testScope.runTest {
            val manager = buildManager()

            val before = System.currentTimeMillis()
            manager.createSession("mypassphrase")
            runCurrent()
            val after = System.currentTimeMillis()

            val timeoutMs = 5 * 60_000L
            verify { sessionAlarm.schedule(match { it in (before + timeoutMs)..(after + timeoutMs) }) }
        }

    @Test
    fun `endSession cancels session alarm`() =
        testScope.runTest {
            val manager = buildManager()

            manager.createSession("mypassphrase")
            runCurrent()
            manager.endSession(EndReason.MANUAL)

            verify { sessionAlarm.cancel() }
        }

    @Test
    fun `touchSession with timeoutMs 0 does not schedule timer`() =
        testScope.runTest {
            every { appPreferences.sessionTimeoutMinutes } returns flowOf(0)

            val manager = buildManager()

            manager.sessionState.test {
                assertEquals(SessionState.Inactive(EndReason.MANUAL), awaitItem())

                manager.createSession("passphrase")
                assertEquals(SessionState.Active, awaitItem())

                advanceTimeBy(delayTimeMillis = 24 * 60 * 60_000L)
                expectNoEvents()

                cancelAndIgnoreRemainingEvents()
            }

            verify(exactly = 0) { sessionAlarm.schedule(any()) }
        }

    @Test
    fun `init with timeoutMs 0 and existing session stays Active indefinitely`() =
        testScope.runTest {
            val lastTouched = System.currentTimeMillis() - 24 * 60 * 60_000L
            every { appPreferences.sessionTimeoutMinutes } returns flowOf(0)
            every { appPreferences.sessionLastTouched } returns flowOf(lastTouched)
            every { keyStore.exists() } returns true

            val manager = buildManager()

            manager.sessionState.test {
                assertEquals(SessionState.Active, awaitItem())
                advanceTimeBy(delayTimeMillis = 24 * 60 * 60_000L)
                expectNoEvents()
                cancelAndIgnoreRemainingEvents()
            }
        }

    @Test
    fun `createSession with timeoutMs 0 asks keyStore to prefer StrongBox`() =
        testScope.runTest {
            every { appPreferences.sessionTimeoutMinutes } returns flowOf(0)

            val manager = buildManager()

            manager.createSession("passphrase")

            verify { keyStore.store(any(), true) }
        }

    @Test
    fun `getPassphrase when inactive throws NoActiveSession`() =
        testScope.runTest {
            val manager = buildManager()

            val ex = runCatching { manager.getPassphrase(mockk()) }.exceptionOrNull()

            assertTrue(ex is SessionError.NoActiveSession)
        }

    // Uses a cold flow backed by CompletableDeferred: emits 5 (for first() callers), then emits
    // the deferred value and completes — ensuring the collect coroutine terminates cleanly.
    @Test
    fun `timeout preference change while Active emits Inactive TIMEOUT_CHANGED`() =
        testScope.runTest {
            val changeSignal = CompletableDeferred<Int>()
            every { appPreferences.sessionTimeoutMinutes } returns
                flow {
                    emit(5)
                    emit(changeSignal.await())
                }

            val manager = buildManager()

            manager.sessionState.test {
                assertEquals(SessionState.Inactive(EndReason.MANUAL), awaitItem())

                manager.createSession("mypassphrase")
                runCurrent()
                assertEquals(SessionState.Active, awaitItem())

                changeSignal.complete(10)
                advanceUntilIdle()
                assertEquals(SessionState.Inactive(EndReason.TIMEOUT_CHANGED), awaitItem())

                cancelAndIgnoreRemainingEvents()
            }
        }

    @Test
    fun `timeout preference change while Inactive has no effect`() =
        testScope.runTest {
            val changeSignal = CompletableDeferred<Int>()
            every { appPreferences.sessionTimeoutMinutes } returns
                flow {
                    emit(5)
                    emit(changeSignal.await())
                }

            val manager = buildManager()

            manager.sessionState.test {
                assertEquals(SessionState.Inactive(EndReason.MANUAL), awaitItem())

                runCurrent()
                changeSignal.complete(10)
                advanceUntilIdle()
                expectNoEvents()

                cancelAndIgnoreRemainingEvents()
            }
        }

    @Test
    fun `getPassphrase with key invalidated ends session with BIOMETRIC_CHANGED and throws NoActiveSession`() =
        testScope.runTest {
            every { keyStore.getDecryptCipher() } throws mockk<KeyPermanentlyInvalidatedException>()

            val manager = buildManager()

            manager.sessionState.test {
                assertEquals(SessionState.Inactive(EndReason.MANUAL), awaitItem())

                manager.createSession("passphrase")
                runCurrent()
                assertEquals(SessionState.Active, awaitItem())

                val ex = runCatching { manager.getPassphrase(mockk()) }.exceptionOrNull()
                assertTrue(ex is SessionError.NoActiveSession)

                assertEquals(SessionState.Inactive(EndReason.BIOMETRIC_CHANGED), awaitItem())
                cancelAndIgnoreRemainingEvents()
            }
        }
}
