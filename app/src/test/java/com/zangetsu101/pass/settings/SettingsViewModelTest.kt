// SPDX-License-Identifier: GPL-3.0-or-later
package com.zangetsu101.pass.settings

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import com.zangetsu101.pass.autofill.AutofillHistory
import com.zangetsu101.pass.gitsync.SyncError
import com.zangetsu101.pass.gitsync.SyncStatus
import com.zangetsu101.pass.keymanagement.KeyManager
import com.zangetsu101.pass.keymanagement.gpg.GpgKeyStoreImpl
import com.zangetsu101.pass.keymanagement.session.EndReason
import com.zangetsu101.pass.keymanagement.session.SessionState
import com.zangetsu101.pass.passstore.PassEntry
import com.zangetsu101.pass.preferences.AppPreferences
import com.zangetsu101.pass.testing.FakeGitSync
import com.zangetsu101.pass.testing.FakeSessionOperations
import com.zangetsu101.pass.testing.GPG_UID
import com.zangetsu101.pass.testing.InMemoryCryptoStore
import com.zangetsu101.pass.testing.armoredKey
import com.zangetsu101.pass.testing.foregroundScope
import com.zangetsu101.pass.testing.testAppPreferences
import com.zangetsu101.pass.testing.testSshKeyStore
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.io.IOException
import java.time.Instant

@OptIn(ExperimentalCoroutinesApi::class)
class SettingsViewModelTest {
    @TempDir lateinit var tempDir: File

    private val testDispatcher = StandardTestDispatcher()

    private val card = PassEntry("cards/visa/daily.gpg", "visa", "daily", File("cards/visa/daily.gpg"), isCard = true)
    private val lastUsedCard = PassEntry("cards/amex/travel.gpg", "amex", "travel", File("cards/amex/travel.gpg"), isCard = true)
    private val cards = listOf(card, lastUsedCard)

    @BeforeEach
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
    }

    @AfterEach
    fun tearDown() {
        Dispatchers.resetMain()
    }

    /** The settings screen over real stores in [tempDir]. */
    private inner class Screen(
        scope: TestScope,
        sessionState: SessionState,
        autofillStore: DataStore<Preferences>?,
    ) {
        val filesDir = File(tempDir, "files").apply { mkdirs() }
        val session = FakeSessionOperations(sessionState)
        val gpgKeyStore = GpgKeyStoreImpl(InMemoryCryptoStore())
        val sshKeyStore = testSshKeyStore()
        val preferences: AppPreferences = scope.testAppPreferences(tempDir)
        val git = FakeGitSync(File(filesDir, "repo"))
        val autofillHistory =
            AutofillHistory(
                autofillStore
                    ?: PreferenceDataStoreFactory.create(
                        scope = scope.foregroundScope(),
                    ) { File(tempDir, "autofill_history.preferences_pb") },
            )

        private val context = mockk<Context> { every { filesDir } returns this@Screen.filesDir }

        fun open() =
            SettingsViewModel(
                context = context,
                sessionOperations = session,
                keyManagement = KeyManager(session, setOf(gpgKeyStore, sshKeyStore)),
                gpgKeyOperations = gpgKeyStore,
                appPreferences = preferences,
                gitSync = git,
                autofillHistory = autofillHistory,
                ioDispatcher = testDispatcher,
            )
    }

    private fun screenTest(
        sessionState: SessionState = SessionState.Inactive(EndReason.MANUAL),
        autofillStore: DataStore<Preferences>? = null,
        body: suspend TestScope.(Screen) -> Unit,
    ) = runTest(testDispatcher) { body(Screen(this, sessionState, autofillStore)) }

    /** Collects each flow in the background, as the screen does, so that a `WhileSubscribed` flow reads its source. */
    private fun TestScope.subscribe(vararg flows: StateFlow<*>) {
        flows.forEach { flow -> backgroundScope.launch { flow.collect {} } }
    }

    @Test
    fun `sessionActive follows the session`() =
        screenTest { screen ->
            val vm = screen.open()
            subscribe(vm.sessionActive)
            advanceUntilIdle()
            assertFalse(vm.sessionActive.value)

            screen.session.createSession("passphrase")
            advanceUntilIdle()

            assertTrue(vm.sessionActive.value)
        }

    @Test
    fun `clearSession ends the session`() =
        screenTest(SessionState.Active) { screen ->
            val vm = screen.open()

            vm.clearSession()

            assertEquals(SessionState.Inactive(EndReason.MANUAL), screen.session.sessionState.value)
        }

    @Test
    fun `the state shows the last sync time from git`() =
        screenTest { screen ->
            screen.git.statusAnswer = { SyncStatus(lastSyncTime = Instant.ofEpochSecond(1_700_000_000)) }

            val vm = screen.open()
            assertEquals(SettingsUiState(), vm.state.value)
            advanceUntilIdle()

            assertEquals(SettingsUiState(lastSyncTime = Instant.ofEpochSecond(1_700_000_000), syncStatusLoaded = true), vm.state.value)
        }

    @Test
    fun `the state shows no sync time when git cannot read the status`() =
        screenTest { screen ->
            screen.git.statusAnswer = { throw SyncError.RemoteUnreachable() }

            val vm = screen.open()
            advanceUntilIdle()

            assertEquals(SettingsUiState(lastSyncTime = null, syncStatusLoaded = true), vm.state.value)
        }

    @Test
    fun `gpgKeyInfo shows the short key ID and the user ID of the imported key`() =
        screenTest { screen ->
            screen.gpgKeyStore.storeImportedGpgKey(armoredKey())

            val vm = screen.open()
            advanceUntilIdle()

            assertEquals(Pair("B60C 36B4", GPG_UID), vm.gpgKeyInfo.value)
        }

    @Test
    fun `gpgKeyInfo is null when no key is imported`() =
        screenTest { screen ->
            val vm = screen.open()
            advanceUntilIdle()

            assertNull(vm.gpgKeyInfo.value)
        }

    @Test
    fun `the Session Timeout, Clipboard Timeout and Default View start at 5 minutes, 45 seconds and tree`() =
        screenTest { screen ->
            val vm = screen.open()
            subscribe(vm.sessionTimeoutMinutes, vm.clipboardTimeoutSeconds, vm.defaultViewTree)
            advanceUntilIdle()

            assertEquals(5, vm.sessionTimeoutMinutes.value)
            assertEquals(45, vm.clipboardTimeoutSeconds.value)
            assertTrue(vm.defaultViewTree.value)
        }

    @Test
    fun `setSessionTimeout saves the Session Timeout`() =
        screenTest { screen ->
            val vm = screen.open()
            subscribe(vm.sessionTimeoutMinutes)

            vm.setSessionTimeout(7)
            advanceUntilIdle()
            assertEquals(7, vm.sessionTimeoutMinutes.value)
            assertEquals(7, screen.preferences.sessionTimeoutMinutes.first())

            vm.setSessionTimeout(15)
            advanceUntilIdle()
            assertEquals(15, vm.sessionTimeoutMinutes.value)
            assertEquals(15, screen.preferences.sessionTimeoutMinutes.first())
        }

    @Test
    fun `setClipboardTimeout saves the Clipboard Timeout`() =
        screenTest { screen ->
            val vm = screen.open()
            subscribe(vm.clipboardTimeoutSeconds)

            vm.setClipboardTimeout(30)
            advanceUntilIdle()
            assertEquals(30, vm.clipboardTimeoutSeconds.value)
            assertEquals(30, screen.preferences.clipboardTimeoutSeconds.first())

            vm.setClipboardTimeout(90)
            advanceUntilIdle()
            assertEquals(90, vm.clipboardTimeoutSeconds.value)
            assertEquals(90, screen.preferences.clipboardTimeoutSeconds.first())
        }

    @Test
    fun `setDefaultView saves the Default View`() =
        screenTest { screen ->
            val vm = screen.open()
            subscribe(vm.defaultViewTree)

            vm.setDefaultView(tree = false)
            advanceUntilIdle()
            assertFalse(vm.defaultViewTree.value)
            assertFalse(screen.preferences.defaultViewTree.first())

            vm.setDefaultView(tree = true)
            advanceUntilIdle()
            assertTrue(vm.defaultViewTree.value)
            assertTrue(screen.preferences.defaultViewTree.first())
        }

    @Test
    fun `clearAllData shows clearing until it is done and then calls onComplete`() =
        screenTest { screen ->
            val vm = screen.open()
            advanceUntilIdle()

            var completed = false
            vm.clearAllData { completed = true }
            assertTrue(vm.state.value.clearing)
            assertFalse(completed)

            advanceUntilIdle()
            assertFalse(vm.state.value.clearing)
            assertTrue(completed)
        }

    @Test
    fun `clearAllData removes the keys, the repo folder and the preferences, and ends the session`() =
        screenTest(SessionState.Active) { screen ->
            screen.gpgKeyStore.storeImportedGpgKey(armoredKey())
            screen.sshKeyStore.generateSshKey()
            File(screen.filesDir, "repo/github.com/alice.gpg").apply { parentFile?.mkdirs() }.writeText("ciphertext")
            File(screen.filesDir, "other.txt").writeText("other")
            screen.preferences.setRemoteUrl("git@github.com:alice/pass.git")
            screen.preferences.setSessionTimeout(15)
            val vm = screen.open()
            advanceUntilIdle()

            vm.clearAllData {}
            advanceUntilIdle()

            assertFalse(screen.gpgKeyStore.exists())
            assertFalse(screen.sshKeyStore.exists())
            assertFalse(File(screen.filesDir, "repo").exists())
            assertTrue(File(screen.filesDir, "other.txt").exists())
            assertEquals("", screen.preferences.remoteUrl.first())
            assertEquals(5, screen.preferences.sessionTimeoutMinutes.first())
            assertEquals(SessionState.Inactive(EndReason.MANUAL), screen.session.sessionState.value)
        }

    @Test
    fun `clearAllData clears the autofill history`() =
        screenTest { screen ->
            screen.autofillHistory.record("shop.example.com", lastUsedCard)
            assertEquals(listOf(lastUsedCard, card), screen.autofillHistory.rank("shop.example.com", cards))
            val vm = screen.open()
            advanceUntilIdle()

            vm.clearAllData {}
            advanceUntilIdle()

            assertEquals(cards, screen.autofillHistory.rank("shop.example.com", cards))
        }

    @Test
    fun `clearAllData completes when the autofill history cannot be cleared`() =
        screenTest(autofillStore = FailingWriteStore()) { screen ->
            val vm = screen.open()
            advanceUntilIdle()

            var completed = false
            vm.clearAllData { completed = true }
            advanceUntilIdle()

            assertFalse(vm.state.value.clearing)
            assertTrue(completed)
        }

    @Test
    fun `clearAutofillHistory clears the autofill history and reports success`() =
        screenTest { screen ->
            screen.autofillHistory.record("shop.example.com", lastUsedCard)
            assertEquals(listOf(lastUsedCard, card), screen.autofillHistory.rank("shop.example.com", cards))
            val vm = screen.open()

            var cleared: Boolean? = null
            vm.clearAutofillHistory { cleared = it }
            advanceUntilIdle()

            assertEquals(true, cleared)
            assertEquals(cards, screen.autofillHistory.rank("shop.example.com", cards))
        }

    @Test
    fun `clearAutofillHistory reports a failure when the autofill history cannot be cleared`() =
        screenTest(autofillStore = FailingWriteStore()) { screen ->
            val vm = screen.open()

            var cleared: Boolean? = null
            vm.clearAutofillHistory { cleared = it }
            advanceUntilIdle()

            assertEquals(false, cleared)
        }

    private class FailingWriteStore : DataStore<Preferences> {
        override val data: Flow<Preferences> = emptyFlow()

        override suspend fun updateData(transform: suspend (t: Preferences) -> Preferences): Preferences =
            throw IOException("read-only store")
    }
}
