// SPDX-License-Identifier: GPL-3.0-or-later
package com.zangetsu101.pass.keymanagement.session

import androidx.fragment.app.FragmentActivity
import com.zangetsu101.pass.testing.MINUTE
import com.zangetsu101.pass.testing.foregroundScope
import com.zangetsu101.pass.testing.testSession
import io.mockk.mockk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

/** The provider over the real [SessionManager], which production binds as both its delegate and its session operations. */
@OptIn(ExperimentalCoroutinesApi::class)
class CachingPassphraseProviderTest {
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

    private fun providerTest(body: suspend TestScope.(SessionManager, CachingPassphraseProvider) -> Unit) =
        runTest(testDispatcher) {
            val session = testSession(tempDir)
            session.preferences.setSessionTimeout(10)
            val manager = session.startManager()
            val provider = CachingPassphraseProvider(delegate = manager, sessionOperations = manager, scope = foregroundScope())
            manager.createSession("p1")
            runCurrent()
            body(manager, provider)
        }

    /** Stores a new passphrase in the active session. The session state does not change, so the cache keeps the old one. */
    private suspend fun TestScope.replacePassphrase(
        manager: SessionManager,
        passphrase: String,
    ) {
        manager.createSession(passphrase)
        runCurrent()
    }

    @Test
    fun `getPassphrase on cache miss returns the session passphrase`() =
        providerTest { _, provider ->
            assertEquals("p1", provider.getPassphrase(activity))
        }

    @Test
    fun `getPassphrase on cache hit returns the cached passphrase`() =
        providerTest { manager, provider ->
            provider.getPassphrase(activity)
            replacePassphrase(manager, "p2")

            assertEquals("p1", provider.getPassphrase(activity))
        }

    @Test
    fun `getPassphrase on cache hit keeps the session active after the old deadline`() =
        providerTest { manager, provider ->
            provider.getPassphrase(activity)
            advanceTimeBy(4 * MINUTE)

            provider.getPassphrase(activity)
            advanceTimeBy(6 * MINUTE + 1)
            runCurrent()

            assertEquals(SessionState.Active, manager.sessionState.value)
        }

    @Test
    fun `getPassphrase on cache miss keeps the session active after the old deadline`() =
        providerTest { manager, provider ->
            advanceTimeBy(4 * MINUTE)

            provider.getPassphrase(activity)
            advanceTimeBy(6 * MINUTE + 1)
            runCurrent()

            assertEquals(SessionState.Active, manager.sessionState.value)
        }

    @Test
    fun `getPassphrase just before 5 minutes returns the cached passphrase`() =
        providerTest { manager, provider ->
            provider.getPassphrase(activity)
            replacePassphrase(manager, "p2")

            advanceTimeBy(299_999L)

            assertEquals("p1", provider.getPassphrase(activity))
        }

    @Test
    fun `getPassphrase after 5 minutes asks the session again`() =
        providerTest { manager, provider ->
            provider.getPassphrase(activity)
            replacePassphrase(manager, "p2")

            advanceTimeBy(300_001L)

            assertEquals("p2", provider.getPassphrase(activity))
        }

    @Test
    fun `an ended session clears the cache so the next call asks the session again`() =
        providerTest { manager, provider ->
            provider.getPassphrase(activity)

            manager.endSession(EndReason.MANUAL)
            runCurrent()
            manager.createSession("p2")
            runCurrent()

            assertEquals("p2", provider.getPassphrase(activity))
        }
}
