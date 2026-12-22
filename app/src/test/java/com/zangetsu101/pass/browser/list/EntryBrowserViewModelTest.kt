// SPDX-License-Identifier: GPL-3.0-or-later
package com.zangetsu101.pass.browser.list

import android.util.Log
import com.zangetsu101.pass.gitsync.SyncError
import com.zangetsu101.pass.gitsync.SyncResult
import com.zangetsu101.pass.gitsync.SyncState
import com.zangetsu101.pass.gitsync.SyncStatus
import com.zangetsu101.pass.gitsync.TrackedBranch
import com.zangetsu101.pass.passstore.PassStoreImpl
import com.zangetsu101.pass.preferences.AppPreferences
import com.zangetsu101.pass.testing.TestPassStore
import com.zangetsu101.pass.testing.testAppPreferences
import com.zangetsu101.pass.testing.testPassStore
import io.mockk.every
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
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
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import java.io.File
import java.io.IOException
import java.time.Instant

@OptIn(ExperimentalCoroutinesApi::class)
class EntryBrowserViewModelTest {
    private val testDispatcher = StandardTestDispatcher()

    @TempDir lateinit var tempDir: File

    private lateinit var store: TestPassStore
    private lateinit var preferences: AppPreferences

    @BeforeEach
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
    }

    @AfterEach
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun browserTest(body: suspend TestScope.() -> Unit) =
        runTest(testDispatcher) {
            store = testPassStore(tempDir)
            preferences = testAppPreferences(tempDir)
            body()
        }

    private fun createViewModel(initialQuery: String = "") =
        EntryBrowserViewModel(initialQuery, store.passStore, store.git, preferences, testDispatcher)

    private val EntryBrowserViewModel.paths get() = state.value.entries.map { it.path }

    @ParameterizedTest(name = "tree view = {0}")
    @ValueSource(booleans = [true, false])
    fun `the list opens in the view that the preference sets`(tree: Boolean) =
        browserTest {
            preferences.setDefaultViewTree(tree)

            val vm = createViewModel()
            advanceUntilIdle()

            assertEquals(tree, vm.state.value.treeView)
        }

    @Test
    fun `the list indexes the store when it opens`() =
        browserTest {
            store.addFile("example.com/alice.gpg")

            val vm = createViewModel()
            advanceUntilIdle()

            assertEquals(listOf("example.com/alice.gpg"), vm.paths)
        }

    @Test
    fun `a switch of the view expands all folders`() =
        browserTest {
            preferences.setDefaultViewTree(true)
            val vm = createViewModel()
            advanceUntilIdle()
            vm.toggleDir("dir/a")
            assertEquals(setOf("dir/a"), vm.state.value.collapsedDirs)

            vm.toggleView()

            assertFalse(vm.state.value.treeView)
            assertEquals(emptySet<String>(), vm.state.value.collapsedDirs)
        }

    @Test
    fun `a second tap on a folder expands it again`() =
        browserTest {
            val vm = createViewModel()
            vm.toggleDir("subdir")
            assertEquals(setOf("subdir"), vm.state.value.collapsedDirs)

            vm.toggleDir("subdir")

            assertEquals(emptySet<String>(), vm.state.value.collapsedDirs)
        }

    @Test
    fun `a sync shows the busy state until it ends and then shows the pulled entries`() =
        browserTest {
            val pulled = CompletableDeferred<Unit>()
            store.git.syncAnswer = {
                pulled.await()
                store.addFile("example.com/bob.gpg")
                SyncResult(listOf("example.com/bob.gpg"), emptyList(), pushedCommits = 0, Instant.EPOCH)
            }
            val vm = createViewModel()
            advanceUntilIdle()

            vm.sync()
            runCurrent()
            assertTrue(vm.state.value.refreshing)

            pulled.complete(Unit)
            advanceUntilIdle()
            assertFalse(vm.state.value.refreshing)
            assertEquals(listOf("example.com/bob.gpg"), vm.paths)
        }

    @Test
    fun `a second request does not start another sync`() =
        browserTest {
            val pulled = CompletableDeferred<Unit>()
            var syncs = 0
            store.git.syncAnswer = {
                pulled.await()
                store.addFile("example.com/pulled-${++syncs}.gpg")
                SyncResult(emptyList(), emptyList(), pushedCommits = 0, Instant.EPOCH)
            }
            val vm = createViewModel()
            advanceUntilIdle()

            vm.sync()
            runCurrent()
            vm.sync()
            pulled.complete(Unit)
            advanceUntilIdle()

            assertEquals(listOf("example.com/pulled-1.gpg"), vm.paths)
        }

    @Test
    fun `a failed sync clears the busy state and refreshes the index`() =
        browserTest {
            store.git.syncAnswer = { throw SyncError.RemoteUnreachable }
            val vm = createViewModel()
            advanceUntilIdle()
            store.addFile("example.com/alice.gpg")

            vm.sync()
            advanceUntilIdle()

            assertFalse(vm.state.value.refreshing)
            assertEquals(listOf("example.com/alice.gpg"), vm.paths)
        }

    @Test
    fun `the initial query applies once and a later search of the user stays`() =
        browserTest {
            store.addFile("example.com/alice.gpg")
            store.addFile("bank.com/bob.gpg")

            val vm = createViewModel("example")
            advanceUntilIdle()
            assertEquals("example", vm.state.value.searchQuery)
            assertEquals(listOf("example.com/alice.gpg", "bank.com/bob.gpg"), vm.paths)

            vm.setSearchQuery("bank")
            store.addFile("bank.com/carol.gpg")
            store.passStore.buildIndex()
            advanceUntilIdle()

            assertEquals("bank", vm.state.value.searchQuery)
            assertEquals(setOf("bank.com/bob.gpg", "bank.com/carol.gpg"), vm.paths.take(2).toSet())
            assertEquals("example.com/alice.gpg", vm.paths.last())
        }

    @Test
    fun `a discard that fails keeps the review open with the error`() =
        browserTest {
            store.git.discardAnswer = { throw IOException("disk is full") }
            val vm = createViewModel()
            advanceUntilIdle()
            vm.openConflictReview()

            vm.askToDiscard()
            vm.discardUnpushed()
            advanceUntilIdle()

            assertEquals(
                ConflictReviewStep.FAILED,
                vm.state.value.conflictReview
                    ?.step,
            )
        }

    @Test
    fun `nothing changes the review while a discard runs`() =
        browserTest {
            val remote = CompletableDeferred<Unit>()
            var discards = 0
            store.git.discardAnswer = { reviewed ->
                remote.await()
                store.addFile("example.com/${reviewed.localCommit}-${++discards}.gpg")
            }
            val vm = createViewModel()
            advanceUntilIdle()
            vm.openConflictReview()
            store.git.syncState.value = SyncState(status = UNPUSHED.copy(localCommit = "newer"), error = CONFLICT)
            vm.askToDiscard()
            vm.discardUnpushed()
            runCurrent()

            vm.keepUnpushed()
            vm.closeReview()
            vm.discardUnpushed()
            runCurrent()
            assertEquals(
                ConflictReviewStep.DISCARDING,
                vm.state.value.conflictReview
                    ?.step,
            )
            remote.complete(Unit)
            advanceUntilIdle()

            assertEquals(listOf("example.com/local-1.gpg"), vm.paths)
            assertEquals(null, vm.state.value.conflictReview)
        }

    @Test
    fun `a sync ends when the entries cannot be read again after it`() =
        browserTest {
            mockkStatic(Log::class)
            every { Log.w(any(), any<String>(), any()) } returns 0
            try {
                var storageWorks = true
                val passStore =
                    PassStoreImpl({ if (storageWorks) store.root else throw IOException("storage is gone") }, testDispatcher)
                val vm = EntryBrowserViewModel("", passStore, store.git, preferences, testDispatcher)
                advanceUntilIdle()
                storageWorks = false

                vm.sync()
                advanceUntilIdle()

                assertFalse(vm.state.value.refreshing)
            } finally {
                unmockkStatic(Log::class)
            }
        }

    private fun EntryBrowserViewModel.openConflictReview() {
        store.git.syncState.value = SyncState(status = UNPUSHED, error = CONFLICT)
        openReview()
    }

    private companion object {
        val CONFLICT = SyncError.Conflict(listOf("gitlab.com/alice"))

        val UNPUSHED = SyncStatus(localCommit = "local", tracked = TrackedBranch("main", "origin/main", "remote"))
    }
}
