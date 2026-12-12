// SPDX-License-Identifier: GPL-3.0-or-later
package com.zangetsu101.pass.session

import app.cash.turbine.test
import com.zangetsu101.pass.keymanagement.GpgPrivateKey
import com.zangetsu101.pass.keymanagement.gpg.GpgKeyStoreImpl
import com.zangetsu101.pass.keymanagement.session.EndReason
import com.zangetsu101.pass.keymanagement.session.SessionManager
import com.zangetsu101.pass.keymanagement.session.SessionState
import com.zangetsu101.pass.testing.InMemoryCryptoStore
import com.zangetsu101.pass.testing.TestSession
import com.zangetsu101.pass.testing.testSession
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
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
import org.junit.jupiter.api.io.TempDir
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.pgpainless.PGPainless
import java.io.File

@OptIn(ExperimentalCoroutinesApi::class)
class SessionStartViewModelTest {
    @TempDir lateinit var tempDir: File

    private val testDispatcher = StandardTestDispatcher()
    private val gpgKeyStore =
        GpgKeyStoreImpl(
            InMemoryCryptoStore(),
        ).apply { storeImportedGpgKey(PGPainless.asciiArmor(key.pgpSecretKeyRing)) }

    @BeforeEach
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
    }

    @AfterEach
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private class Screen(
        val session: TestSession,
        val manager: SessionManager,
        val viewModel: SessionStartViewModel,
    )

    /** Opens the screen after the session ended with [reason], or with no session before it when [reason] is `null`. */
    private fun screenTest(
        reason: EndReason? = null,
        body: suspend TestScope.(Screen) -> Unit,
    ) = runTest(testDispatcher) {
        val session = testSession(tempDir)
        val manager = session.startManager()
        if (reason != null) {
            manager.createSession(PASSPHRASE)
            manager.endSession(reason)
        }
        runCurrent()
        val viewModel = SessionStartViewModel(gpgKeyStore, manager, session.preferences, testDispatcher)
        runCurrent()
        body(Screen(session, manager, viewModel))
    }

    @Test
    fun `with no session before it the title is start session`() =
        screenTest { screen ->
            assertEquals("start session", screen.viewModel.state.value.title)
        }

    @ParameterizedTest
    @CsvSource(
        "MANUAL, start session",
        "BIOMETRIC_CHANGED, security change detected",
        "TIMEOUT, session expired",
        "TIMEOUT_CHANGED, session timeout changed",
    )
    fun `the title shows why the session ended`(
        reason: EndReason,
        title: String,
    ) = screenTest(reason) { screen ->
        assertEquals(title, screen.viewModel.state.value.title)
    }

    @Test
    fun `the state shows the session timeout from the preferences and its changes`() =
        screenTest { screen ->
            screen.session.preferences.setSessionTimeout(7)
            runCurrent()
            assertEquals(7, screen.viewModel.state.value.sessionTimeoutMinutes)

            screen.session.preferences.setSessionTimeout(15)
            runCurrent()

            assertEquals(15, screen.viewModel.state.value.sessionTimeoutMinutes)
        }

    @Test
    fun `submit with empty passphrase changes nothing and starts no session`() =
        screenTest { screen ->
            val before = screen.viewModel.state.value

            screen.viewModel.submit()
            runCurrent()

            assertEquals(before, screen.viewModel.state.value)
            assertEquals(SessionState.Inactive(EndReason.MANUAL), screen.manager.sessionState.value)
            assertFalse(screen.session.keyStore.exists())
        }

    @Test
    fun `submit with the right passphrase emits loading then success and starts the session`() =
        screenTest { screen ->
            screen.viewModel.setPassphrase(PASSPHRASE)

            screen.viewModel.state.test {
                awaitItem()

                screen.viewModel.submit()

                val loading = awaitItem()
                assertTrue(loading.loading)
                assertFalse(loading.success)

                runCurrent()

                val success = awaitItem()
                assertTrue(success.success)
                assertFalse(success.loading)

                cancelAndIgnoreRemainingEvents()
            }
            assertEquals(SessionState.Active, screen.manager.sessionState.value)
            assertArrayEquals(PASSPHRASE.toByteArray(), screen.session.keyStore.stored())
        }

    @Test
    fun `submit with a wrong passphrase emits loading then the error and starts no session`() =
        screenTest { screen ->
            screen.viewModel.setPassphrase("wrong-passphrase")

            screen.viewModel.state.test {
                awaitItem()

                screen.viewModel.submit()

                val loading = awaitItem()
                assertTrue(loading.loading)
                assertNull(loading.error)

                runCurrent()

                val error = awaitItem()
                assertFalse(error.loading)
                assertEquals("wrong passphrase", error.error)

                cancelAndIgnoreRemainingEvents()
            }
            assertEquals(SessionState.Inactive(EndReason.MANUAL), screen.manager.sessionState.value)
            assertFalse(screen.session.keyStore.exists())
        }

    companion object {
        private const val PASSPHRASE = "correct horse"

        /** Key generation is slow, so all tests share one key. */
        private val key: GpgPrivateKey by lazy {
            PGPainless.getInstance().generateKey().modernKeyRing("Alice <alice@example.com>", PASSPHRASE)
        }
    }
}
