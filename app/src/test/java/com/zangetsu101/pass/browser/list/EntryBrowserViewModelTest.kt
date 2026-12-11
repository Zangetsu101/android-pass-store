// SPDX-License-Identifier: GPL-3.0-or-later
package com.zangetsu101.pass.browser.list

import com.zangetsu101.pass.gitsync.GitSync
import com.zangetsu101.pass.gitsync.SyncError
import com.zangetsu101.pass.gitsync.SyncResult
import com.zangetsu101.pass.gitsync.SyncState
import com.zangetsu101.pass.gitsync.SyncStatus
import com.zangetsu101.pass.passstore.PassEntry
import com.zangetsu101.pass.passstore.PassStore
import com.zangetsu101.pass.preferences.AppPreferences
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.io.File
import java.time.Instant

@OptIn(ExperimentalCoroutinesApi::class)
class EntryBrowserViewModelTest {
    private val testDispatcher = StandardTestDispatcher()

    private val passStore = mockk<PassStore>()
    private val gitSync = mockk<GitSync>()
    private val appPreferences = mockk<AppPreferences>()

    private val fakeEntry =
        PassEntry(
            path = "test/secret.gpg",
            domain = "example.com",
            username = "user@example.com",
            encryptedFile = File("test/secret.gpg"),
        )

    @BeforeEach
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
        every { appPreferences.defaultViewTree } returns flowOf(true)
        every { passStore.index } returns MutableStateFlow(emptyList())
        coEvery { passStore.buildIndex() } returns emptyList()
        every { passStore.search(any()) } returns emptyList()
        every { gitSync.syncState } returns MutableStateFlow(SyncState())
        coEvery { gitSync.syncStatus() } returns SyncStatus()
        coEvery { gitSync.sync() } returns SyncResult(emptyList(), emptyList(), Instant.now())
    }

    @AfterEach
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun createViewModel(initialQuery: String = "") =
        EntryBrowserViewModel(
            initialQuery = initialQuery,
            passStore = passStore,
            gitSync = gitSync,
            appPreferences = appPreferences,
            ioDispatcher = testDispatcher,
        )

    @Test
    fun `the list opens in the view that the preference sets`() =
        runTest(testDispatcher) {
            every { appPreferences.defaultViewTree } returns flowOf(false)
            val vm = createViewModel()
            advanceUntilIdle()
            assertEquals(false, vm.state.value.treeView)
        }

    @Test
    fun `the list shows the entries in the store index`() =
        runTest(testDispatcher) {
            every { passStore.index } returns MutableStateFlow(listOf(fakeEntry))
            val vm = createViewModel()
            advanceUntilIdle()
            assertEquals(listOf(fakeEntry), vm.state.value.entries)
        }

    @Test
    fun `a switch of the view expands all folders`() =
        runTest(testDispatcher) {
            every { appPreferences.defaultViewTree } returns flowOf(true)
            val vm = createViewModel()
            advanceUntilIdle()
            assertTrue(vm.state.value.treeView)

            vm.toggleDir("dir/a")
            assertEquals(setOf("dir/a"), vm.state.value.collapsedDirs)

            vm.toggleView()

            assertFalse(vm.state.value.treeView)
            assertEquals(emptySet<String>(), vm.state.value.collapsedDirs)
        }

    @Test
    fun `a second tap on a folder expands it again`() =
        runTest(testDispatcher) {
            val vm = createViewModel()
            vm.toggleDir("subdir")
            assertEquals(setOf("subdir"), vm.state.value.collapsedDirs)
            vm.toggleDir("subdir")
            assertEquals(emptySet<String>(), vm.state.value.collapsedDirs)
        }

    @Test
    fun `a sync shows the busy state until it ends`() =
        runTest(testDispatcher) {
            val vm = createViewModel()
            advanceUntilIdle()

            vm.sync()
            assertTrue(vm.state.value.syncing)

            advanceUntilIdle()
            assertFalse(vm.state.value.syncing)
            coVerify { gitSync.sync() }
        }

    @Test
    fun `a second request does not start another sync`() =
        runTest(testDispatcher) {
            val syncLatch = CompletableDeferred<SyncResult>()
            coEvery { gitSync.sync() } coAnswers { syncLatch.await() }

            val vm = createViewModel()
            advanceUntilIdle()

            vm.sync()
            assertTrue(vm.state.value.syncing)

            vm.sync()

            syncLatch.complete(SyncResult(emptyList(), emptyList(), Instant.now()))
            advanceUntilIdle()

            coVerify(exactly = 1) { gitSync.sync() }
        }

    @Test
    fun `a failed sync clears the busy state and refreshes the index`() =
        runTest(testDispatcher) {
            val index = MutableStateFlow(emptyList<PassEntry>())
            var entriesOnDisk = emptyList<PassEntry>()
            val initialBuild = CompletableDeferred<Unit>()
            every { passStore.index } returns index
            coEvery { passStore.buildIndex() } coAnswers {
                index.value = entriesOnDisk
                initialBuild.complete(Unit)
                entriesOnDisk
            }
            coEvery { gitSync.sync() } throws SyncError.RemoteUnreachable()

            val vm = createViewModel()
            initialBuild.await()
            advanceUntilIdle()
            assertEquals(emptyList<PassEntry>(), vm.state.value.entries)

            entriesOnDisk = listOf(fakeEntry)
            vm.sync()
            advanceUntilIdle()

            assertFalse(vm.state.value.syncing)
            assertEquals(listOf(fakeEntry), vm.state.value.entries)
        }
}
