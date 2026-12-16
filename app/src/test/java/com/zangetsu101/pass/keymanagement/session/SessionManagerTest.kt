// SPDX-License-Identifier: GPL-3.0-or-later
package com.zangetsu101.pass.keymanagement.session

import androidx.fragment.app.FragmentActivity
import com.zangetsu101.pass.testing.MINUTE
import com.zangetsu101.pass.testing.TestSession
import com.zangetsu101.pass.testing.testSession
import io.mockk.mockk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.io.TempDir
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import java.io.File

private val ACTIVE = SessionState.Active
private val TIMED_OUT = SessionState.Inactive(EndReason.TIMEOUT)
private val INACTIVE_MANUAL = SessionState.Inactive(EndReason.MANUAL)

@OptIn(ExperimentalCoroutinesApi::class)
class SessionManagerTest {
    @TempDir lateinit var tempDir: File

    private val testDispatcher = StandardTestDispatcher()
    private val activity: FragmentActivity = mockk()

    @BeforeEach
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
    }

    @AfterEach
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun sessionTest(
        maxBytes: Int = 190,
        body: suspend TestScope.(TestSession) -> Unit,
    ) = runTest(testDispatcher) { body(testSession(tempDir, maxBytes)) }

    /** Stores a session as an earlier app process left it: the passphrase in the key store and the last touch [ago] ms before now. */
    private suspend fun TestSession.leaveSession(ago: Long) {
        keyStore.store("mypassphrase".toByteArray())
        preferences.setSessionLastTouched(clock.millis() - ago)
    }

    @ParameterizedTest
    @CsvSource("5", "10")
    fun `a session that an earlier process left stays active until the configured timeout since the last touch`(minutes: Int) =
        sessionTest { session ->
            session.preferences.setSessionTimeout(minutes)
            session.leaveSession(ago = minutes * MINUTE - 1)

            val manager = session.startManager()
            runCurrent()

            assertEquals(ACTIVE, manager.sessionState.value)
            assertTrue(session.keyStore.exists())
        }

    @ParameterizedTest
    @CsvSource("5, 0", "5, 1", "10, 0", "10, 1")
    fun `a session that an earlier process left ends with TIMEOUT at and after the configured timeout since the last touch`(
        minutes: Int,
        overMs: Long,
    ) = sessionTest { session ->
        session.preferences.setSessionTimeout(minutes)
        session.leaveSession(ago = minutes * MINUTE + overMs)

        val manager = session.startManager()
        runCurrent()

        assertEquals(TIMED_OUT, manager.sessionState.value)
        assertFalse(session.keyStore.exists())
        assertEquals(0, session.timer.starts)
        assertNull(session.alarm.scheduledAt)
    }

    @ParameterizedTest
    @CsvSource("5", "0")
    fun `a session from an earlier boot ends when the manager starts and never starts the timer`(minutes: Int) =
        sessionTest { session ->
            session.preferences.setSessionTimeout(minutes)
            session.leaveSession(ago = 1 * MINUTE)
            session.bootTime = session.clock.millis() - 1 * MINUTE + 1

            val manager = session.startManager()
            runCurrent()

            assertEquals(INACTIVE_MANUAL, manager.sessionState.value)
            assertFalse(session.keyStore.exists())
            assertEquals(0, session.timer.starts)
            assertNull(session.alarm.scheduledAt)
        }

    @Test
    fun `a session from this boot stays active when the manager starts`() =
        sessionTest { session ->
            session.leaveSession(ago = 1 * MINUTE)
            session.bootTime = session.clock.millis() - 1 * MINUTE

            val manager = session.startManager()
            runCurrent()

            assertEquals(ACTIVE, manager.sessionState.value)
            assertEquals(1, session.timer.starts)
        }

    @Test
    fun `a session that an earlier process left keeps the deadline of its last touch`() =
        sessionTest { session ->
            session.leaveSession(ago = 1 * MINUTE)
            val deadline = session.clock.millis() + 4 * MINUTE

            val manager = session.startManager()
            runCurrent()

            assertEquals(deadline, session.alarm.scheduledAt)
            assertTrue(session.timer.running)
            advanceTimeBy(4 * MINUTE - 1)
            assertEquals(ACTIVE, manager.sessionState.value)
            advanceTimeBy(1)
            runCurrent()
            assertEquals(TIMED_OUT, manager.sessionState.value)
        }

    @Test
    fun `a session that an earlier process left with no key in the key store is inactive`() =
        sessionTest { session ->
            session.preferences.setSessionLastTouched(session.clock.millis())

            val manager = session.startManager()
            runCurrent()

            assertEquals(INACTIVE_MANUAL, manager.sessionState.value)
            assertFalse(session.timer.running)
        }

    @Test
    fun `with no earlier session the manager starts inactive`() =
        sessionTest { session ->
            val manager = session.startManager()
            runCurrent()

            assertEquals(INACTIVE_MANUAL, manager.sessionState.value)
            assertNull(session.alarm.scheduledAt)
        }

    @ParameterizedTest
    @CsvSource("190, 189", "190, 190", "64, 63", "64, 64")
    fun `createSession accepts a passphrase up to keyStore maxBytes`(
        maxBytes: Int,
        passphraseBytes: Int,
    ) = sessionTest(maxBytes) { session ->
        val manager = session.startManager()

        manager.createSession("a".repeat(passphraseBytes))

        assertEquals(ACTIVE, manager.sessionState.value)
    }

    @ParameterizedTest
    @CsvSource("190, 191", "64, 65")
    fun `createSession rejects a passphrase over keyStore maxBytes with PassphraseTooLong`(
        maxBytes: Int,
        passphraseBytes: Int,
    ) = sessionTest(maxBytes) { session ->
        val manager = session.startManager()

        assertThrows<SessionError.PassphraseTooLong> { manager.createSession("a".repeat(passphraseBytes)) }
        runCurrent()

        assertEquals(INACTIVE_MANUAL, manager.sessionState.value)
        assertFalse(session.keyStore.exists())
    }

    @Test
    fun `createSession stores the passphrase and the time of the touch`() =
        sessionTest { session ->
            val manager = session.startManager()

            manager.createSession("mypassphrase")
            runCurrent()

            assertEquals(ACTIVE, manager.sessionState.value)
            assertArrayEquals("mypassphrase".toByteArray(), session.keyStore.stored())
            assertEquals(false, session.keyStore.preferredStrongBox)
            assertEquals(session.clock.millis(), session.preferences.sessionLastTouched.first())
            assertTrue(session.timer.running)
        }

    @Test
    fun `endSession MANUAL on an active session deletes the passphrase and cancels the alarm and the timer`() =
        sessionTest { session ->
            val manager = session.startManager()
            manager.createSession("mypassphrase")
            runCurrent()

            manager.endSession(EndReason.MANUAL)

            assertEquals(INACTIVE_MANUAL, manager.sessionState.value)
            assertFalse(session.keyStore.exists())
            assertNull(session.alarm.scheduledAt)
            assertFalse(session.timer.running)
        }

    @ParameterizedTest
    @CsvSource("5", "10")
    fun `a new session stays active until the configured timeout`(minutes: Int) =
        sessionTest { session ->
            session.preferences.setSessionTimeout(minutes)
            val manager = session.startManager()
            manager.createSession("mypassphrase")
            runCurrent()

            advanceTimeBy(minutes * MINUTE - 1)
            runCurrent()

            assertEquals(ACTIVE, manager.sessionState.value)
            assertTrue(session.keyStore.exists())
        }

    @ParameterizedTest
    @CsvSource("5, 0", "5, 1", "10, 0", "10, 1")
    fun `a new session ends with TIMEOUT at and after the configured timeout`(
        minutes: Int,
        overMs: Long,
    ) = sessionTest { session ->
        session.preferences.setSessionTimeout(minutes)
        val manager = session.startManager()
        manager.createSession("mypassphrase")
        runCurrent()

        advanceTimeBy(minutes * MINUTE + overMs)
        runCurrent()

        assertEquals(TIMED_OUT, manager.sessionState.value)
        assertFalse(session.keyStore.exists())
    }

    // delay() pauses in deep sleep, so the alarm must use wall-clock time.
    @ParameterizedTest
    @CsvSource("5", "10")
    fun `createSession schedules the session alarm at now plus the configured timeout`(minutes: Int) =
        sessionTest { session ->
            session.preferences.setSessionTimeout(minutes)
            val manager = session.startManager()

            manager.createSession("mypassphrase")
            runCurrent()

            assertEquals(session.clock.millis() + minutes * MINUTE, session.alarm.scheduledAt)
        }

    @Test
    fun `touchSession at 4 minutes moves a 5 minute timeout to 9 minutes`() =
        sessionTest { session ->
            val fourMinutes = 4 * MINUTE
            val manager = session.startManager()
            manager.createSession("mypassphrase")
            runCurrent()

            advanceTimeBy(fourMinutes)
            manager.touchSession()
            runCurrent()

            assertEquals(session.clock.millis() + 5 * MINUTE, session.alarm.scheduledAt)
            assertEquals(session.clock.millis(), session.preferences.sessionLastTouched.first())
            advanceTimeBy(5 * MINUTE - 1)
            assertEquals(ACTIVE, manager.sessionState.value)
            advanceTimeBy(1)
            runCurrent()
            assertEquals(TIMED_OUT, manager.sessionState.value)
        }

    @Test
    fun `with a timeout of 0 a new session never ends and has no alarm`() =
        sessionTest { session ->
            session.preferences.setSessionTimeout(0)
            val manager = session.startManager()

            manager.createSession("passphrase")
            advanceTimeBy(24 * 60 * MINUTE)
            runCurrent()

            assertEquals(ACTIVE, manager.sessionState.value)
            assertNull(session.alarm.scheduledAt)
        }

    @Test
    fun `with a timeout of 0 a session that an earlier process left stays active`() =
        sessionTest { session ->
            session.preferences.setSessionTimeout(0)
            session.leaveSession(ago = 24 * 60 * MINUTE)

            val manager = session.startManager()
            advanceTimeBy(24 * 60 * MINUTE)
            runCurrent()

            assertEquals(ACTIVE, manager.sessionState.value)
        }

    @Test
    fun `createSession with a timeout of 0 asks keyStore to prefer StrongBox`() =
        sessionTest { session ->
            session.preferences.setSessionTimeout(0)
            val manager = session.startManager()

            manager.createSession("passphrase")

            assertEquals(true, session.keyStore.preferredStrongBox)
        }

    @Test
    fun `getPassphrase returns the stored passphrase and moves the deadline`() =
        sessionTest { session ->
            val manager = session.startManager()
            manager.createSession("mypassphrase")
            runCurrent()
            advanceTimeBy(4 * MINUTE)

            assertEquals("mypassphrase", manager.getPassphrase(activity))
            advanceTimeBy(1 * MINUTE + 1)
            runCurrent()

            assertEquals(ACTIVE, manager.sessionState.value)
        }

    @Test
    fun `getPassphrase when inactive throws NoActiveSession`() =
        sessionTest { session ->
            val manager = session.startManager()

            assertThrows<SessionError.NoActiveSession> { manager.getPassphrase(activity) }
        }

    @Test
    fun `timeout preference change while Active emits Inactive TIMEOUT_CHANGED`() =
        sessionTest { session ->
            val manager = session.startManager()
            manager.createSession("mypassphrase")
            runCurrent()

            session.preferences.setSessionTimeout(10)
            runCurrent()

            assertEquals(SessionState.Inactive(EndReason.TIMEOUT_CHANGED), manager.sessionState.value)
            assertFalse(session.keyStore.exists())
        }

    @Test
    fun `timeout preference change while Inactive has no effect`() =
        sessionTest { session ->
            val manager = session.startManager()
            runCurrent()

            session.preferences.setSessionTimeout(10)
            runCurrent()

            assertEquals(INACTIVE_MANUAL, manager.sessionState.value)
        }

    @Test
    fun `getPassphrase with key invalidated ends session with BIOMETRIC_CHANGED and throws NoActiveSession`() =
        sessionTest { session ->
            val manager = session.startManager()
            manager.createSession("passphrase")
            runCurrent()
            session.keyStore.invalidate()

            assertThrows<SessionError.NoActiveSession> { manager.getPassphrase(activity) }

            assertEquals(SessionState.Inactive(EndReason.BIOMETRIC_CHANGED), manager.sessionState.value)
            assertFalse(session.keyStore.exists())
        }
}
