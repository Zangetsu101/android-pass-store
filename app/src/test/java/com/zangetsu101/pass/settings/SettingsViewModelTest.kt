// SPDX-License-Identifier: GPL-3.0-or-later
package com.zangetsu101.pass.settings

import android.util.Log
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.zangetsu101.pass.autofill.AutofillHistory
import com.zangetsu101.pass.autofill.FillTarget
import com.zangetsu101.pass.gitsync.RepositoryLocation
import com.zangetsu101.pass.gitsync.SyncError
import com.zangetsu101.pass.gitsync.SyncStatus
import com.zangetsu101.pass.keymanagement.KeyManager
import com.zangetsu101.pass.keymanagement.crypto.CryptoStore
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
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assumptions.assumeFalse
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.io.IOException
import java.security.KeyStoreException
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
        mockkStatic(Log::class)
        every { Log.w(any(), any<String>(), any()) } returns 0
    }

    @AfterEach
    fun tearDown() {
        unmockkStatic(Log::class)
        Dispatchers.resetMain()
    }

    /** The settings screen over real stores in [tempDir]. */
    private inner class Screen(
        scope: TestScope,
        sessionState: SessionState,
        autofillStore: DataStore<Preferences>?,
        preferencesStore: DataStore<Preferences>?,
        private val brokenKeyStores: List<CryptoStore>,
    ) {
        val filesDir = File(tempDir, "files").apply { mkdirs() }
        val session = FakeSessionOperations(sessionState)
        val gpgKeyStore = GpgKeyStoreImpl(InMemoryCryptoStore())
        val sshKeyStore = testSshKeyStore()
        val preferences: AppPreferences = preferencesStore?.let(::AppPreferences) ?: scope.testAppPreferences(tempDir)
        val git = FakeGitSync(File(filesDir, "repo"))
        val autofillHistory =
            AutofillHistory(
                autofillStore
                    ?: PreferenceDataStoreFactory.create(
                        scope = scope.foregroundScope(),
                    ) { File(tempDir, "autofill_history.preferences_pb") },
            )

        fun open() =
            SettingsViewModel(
                repository = RepositoryLocation { File(filesDir, "repo") },
                sessionOperations = session,
                keyManagement = KeyManager(session, brokenKeyStores.toSet() + gpgKeyStore + sshKeyStore),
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
        preferencesStore: DataStore<Preferences>? = null,
        brokenKeyStores: List<CryptoStore> = emptyList(),
        body: suspend TestScope.(Screen) -> Unit,
    ) = runTest(testDispatcher) { body(Screen(this, sessionState, autofillStore, preferencesStore, brokenKeyStores)) }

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
            screen.git.statusAnswer = { throw SyncError.RemoteUnreachable }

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
    fun `clearAllData shows clearing until it is done and then opens onboarding`() =
        screenTest { screen ->
            val vm = screen.open()
            advanceUntilIdle()

            var result: ClearResult? = null
            vm.clearAllData { result = it }
            assertTrue(vm.state.value.clearing)
            assertNull(result)

            advanceUntilIdle()
            assertFalse(vm.state.value.clearing)
            assertEquals(ClearResult.ALL_DELETED, result)
            assertNull(result!!.message)
            assertTrue(result!!.opensOnboarding)
        }

    @Test
    fun `clearAllData removes the keys, the repo folder and the preferences, and ends the session`() =
        screenTest(SessionState.Active) { screen ->
            screen.storeData()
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
            assertEquals(null, screen.preferences.lastSyncEpochMs.first())
            assertEquals(SessionState.Inactive(EndReason.MANUAL), screen.session.sessionState.value)
        }

    @Test
    fun `clearAllData clears the autofill history`() =
        screenTest { screen ->
            screen.autofillHistory.record(FillTarget.Web("shop.example.com"), lastUsedCard)
            assertEquals(listOf(lastUsedCard, card), screen.autofillHistory.rank(FillTarget.Web("shop.example.com"), cards))
            val vm = screen.open()
            advanceUntilIdle()

            vm.clearAllData {}
            advanceUntilIdle()

            assertEquals(cards, screen.autofillHistory.rank(FillTarget.Web("shop.example.com"), cards))
        }

    @Test
    fun `clearAllData deletes nothing and stays on settings when the preferences cannot be cleared`() =
        screenTest(SessionState.Active, preferencesStore = FailingWriteStore()) { screen ->
            screen.storeData(withPreferences = false)
            screen.autofillHistory.record(FillTarget.Web("shop.example.com"), lastUsedCard)
            val vm = screen.open()
            advanceUntilIdle()

            var result: ClearResult? = null
            vm.clearAllData { result = it }
            advanceUntilIdle()

            assertEquals(ClearResult.NOTHING_DELETED, result)
            assertEquals("could not delete the local store · try again", result!!.message)
            assertFalse(result!!.opensOnboarding)
            assertFalse(vm.state.value.clearing)
            assertTrue(screen.gpgKeyStore.exists())
            assertTrue(screen.sshKeyStore.exists())
            assertTrue(File(screen.filesDir, "repo/github.com/alice.gpg").isFile)
            assertEquals(SessionState.Active, screen.session.sessionState.value)
            assertEquals(listOf(lastUsedCard, card), screen.autofillHistory.rank(FillTarget.Web("shop.example.com"), cards))
        }

    @Test
    fun `clearAllData reports no result when the screen closes during the delete`() =
        screenTest(preferencesStore = HangingWriteStore()) { screen ->
            val owner = ViewModelStore()
            val vm = ViewModelProvider.create(owner, viewModelFactory { initializer { screen.open() } })[SettingsViewModel::class]

            var result: ClearResult? = null
            vm.clearAllData { result = it }
            runCurrent()
            owner.clear()
            advanceUntilIdle()

            assertNull(result)
        }

    @Test
    fun `clearAllData deletes the rest and opens onboarding when a key store cannot delete its key`() =
        screenTest(SessionState.Active, brokenKeyStores = listOf(UndeletableKeyStore())) { screen ->
            screen.storeData()
            screen.autofillHistory.record(FillTarget.Web("shop.example.com"), lastUsedCard)
            val vm = screen.open()
            advanceUntilIdle()

            var result: ClearResult? = null
            vm.clearAllData { result = it }
            advanceUntilIdle()

            assertEquals(ClearResult.SOME_DATA_LEFT, result)
            assertEquals("could not delete some local data", result!!.message)
            assertTrue(result!!.opensOnboarding)
            assertFalse(vm.state.value.clearing)
            assertFalse(screen.gpgKeyStore.exists())
            assertFalse(screen.sshKeyStore.exists())
            assertFalse(File(screen.filesDir, "repo").exists())
            assertEquals("", screen.preferences.remoteUrl.first())
            assertEquals(SessionState.Inactive(EndReason.MANUAL), screen.session.sessionState.value)
            assertEquals(cards, screen.autofillHistory.rank(FillTarget.Web("shop.example.com"), cards))
        }

    @Test
    fun `clearAllData deletes the rest and opens onboarding when the repo folder cannot be fully deleted`() =
        screenTest { screen ->
            screen.storeData()
            val locked = File(screen.filesDir, "repo/locked").apply { mkdirs() }
            File(locked, "entry.gpg").writeText("ciphertext")
            locked.setWritable(false)
            assumeFalse(locked.canWrite(), "file permissions have no effect for root")
            try {
                val vm = screen.open()
                advanceUntilIdle()

                var result: ClearResult? = null
                vm.clearAllData { result = it }
                advanceUntilIdle()

                assertEquals(ClearResult.SOME_DATA_LEFT, result)
                assertFalse(screen.gpgKeyStore.exists())
                assertFalse(screen.sshKeyStore.exists())
                assertFalse(File(screen.filesDir, "repo/github.com/alice.gpg").exists())
                assertEquals("", screen.preferences.remoteUrl.first())
            } finally {
                locked.setWritable(true)
            }
        }

    @Test
    fun `clearAllData opens onboarding and says that data was left when the Autofill History cannot be cleared`() =
        screenTest(autofillStore = FailingWriteStore()) { screen ->
            val vm = screen.open()
            advanceUntilIdle()

            var result: ClearResult? = null
            vm.clearAllData { result = it }
            advanceUntilIdle()

            assertFalse(vm.state.value.clearing)
            assertEquals(ClearResult.SOME_DATA_LEFT, result)
        }

    @Test
    fun `clearAutofillHistory clears the autofill history and reports success`() =
        screenTest { screen ->
            screen.autofillHistory.record(FillTarget.Web("shop.example.com"), lastUsedCard)
            assertEquals(listOf(lastUsedCard, card), screen.autofillHistory.rank(FillTarget.Web("shop.example.com"), cards))
            val vm = screen.open()

            var cleared: Boolean? = null
            vm.clearAutofillHistory { cleared = it }
            advanceUntilIdle()

            assertEquals(true, cleared)
            assertEquals(cards, screen.autofillHistory.rank(FillTarget.Web("shop.example.com"), cards))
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

    private suspend fun Screen.storeData(withPreferences: Boolean = true) {
        gpgKeyStore.storeImportedGpgKey(armoredKey())
        sshKeyStore.generateSshKey()
        File(filesDir, "repo/github.com/alice.gpg").apply { parentFile?.mkdirs() }.writeText("ciphertext")
        File(filesDir, "other.txt").writeText("other")
        if (withPreferences) {
            preferences.setRemoteUrl("git@github.com:alice/pass.git")
            preferences.setSessionTimeout(15)
            preferences.setLastSyncEpochMs(1_700_000_000_000L)
        }
    }

    /** A key in the Android Keystore that the system refuses to delete. */
    private class UndeletableKeyStore : CryptoStore {
        override fun exists() = true

        override fun delete() = throw KeyStoreException("the keystore is locked")
    }

    private class HangingWriteStore : DataStore<Preferences> {
        override val data: Flow<Preferences> = emptyFlow()

        override suspend fun updateData(transform: suspend (t: Preferences) -> Preferences): Preferences = awaitCancellation()
    }

    private class FailingWriteStore : DataStore<Preferences> {
        override val data: Flow<Preferences> = emptyFlow()

        override suspend fun updateData(transform: suspend (t: Preferences) -> Preferences): Preferences =
            throw IOException("read-only store")
    }
}
