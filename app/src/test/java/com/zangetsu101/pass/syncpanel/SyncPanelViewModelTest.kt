// SPDX-License-Identifier: GPL-3.0-or-later
package com.zangetsu101.pass.syncpanel

import android.util.Log
import com.zangetsu101.pass.gitsync.SyncError
import com.zangetsu101.pass.gitsync.SyncStatus
import com.zangetsu101.pass.passstore.PassStoreImpl
import com.zangetsu101.pass.testing.FakeGitSync
import com.zangetsu101.pass.testing.TestPassStore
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
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.io.IOException

@OptIn(ExperimentalCoroutinesApi::class)
class SyncPanelViewModelTest {
    @TempDir lateinit var tempDir: File

    private val dispatcher = StandardTestDispatcher()
    private val status = SyncStatus(localCommit = "local", upstreamCommit = "remote")

    @BeforeEach
    fun setUp() {
        Dispatchers.setMain(dispatcher)
    }

    @AfterEach
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private suspend fun TestScope.storeWithUnpushedEntry(): TestPassStore {
        val store = testPassStore(tempDir)
        store.write(REMOTE_ENTRY, "remote-password")
        store.write(UNPUSHED_ENTRY, "unpushed-password")
        advanceUntilIdle()
        return store
    }

    @Test
    fun `a discard that succeeds shows the entries of the remote and closes the panel`() =
        runTest(dispatcher) {
            val store = storeWithUnpushedEntry()
            store.git.discardAnswer = { File(store.root, UNPUSHED_ENTRY).delete() }
            val viewModel = SyncPanelViewModel(store.git, store.passStore)

            viewModel.discardUnpushed(status)
            assertEquals(DiscardState(running = true), viewModel.discardState.value)
            advanceUntilIdle()

            assertEquals(
                listOf("github.com/alice.gpg"),
                store.passStore.index.value
                    .map { it.path },
            )
            assertEquals(DiscardState(done = true), viewModel.discardState.value)
        }

    @Test
    fun `a discard that the remote rejects stays in the panel with the message of the sync error`() =
        runTest(dispatcher) {
            val store = storeWithUnpushedEntry()
            store.git.discardAnswer = { throw SyncError.RecoveryFailure("sync again") }
            val viewModel = SyncPanelViewModel(store.git, store.passStore)

            viewModel.discardUnpushed(status)
            advanceUntilIdle()

            assertEquals(DiscardState(error = "sync again"), viewModel.discardState.value)
            assertEquals(
                emptyList<String>(),
                store.passStore.index.value
                    .map { it.path },
            )
        }

    @Test
    fun `a discard that fails with an error that is not a sync error tells the user to check sync`() =
        runTest(dispatcher) {
            val store = storeWithUnpushedEntry()
            store.git.discardAnswer = { throw IOException("disk is full") }
            val viewModel = SyncPanelViewModel(store.git, store.passStore)

            viewModel.discardUnpushed(status)
            advanceUntilIdle()

            assertEquals(DiscardState(error = "could not finish discarding. return home and check sync."), viewModel.discardState.value)
        }

    @Test
    fun `a second discard while the first one runs does nothing`() =
        runTest(dispatcher) {
            val store = storeWithUnpushedEntry()
            val remote = CompletableDeferred<Unit>()
            val discards = mutableListOf<SyncStatus>()
            store.git.discardAnswer = { expected ->
                discards += expected
                remote.await()
            }
            val viewModel = SyncPanelViewModel(store.git, store.passStore)
            viewModel.discardUnpushed(status)
            runCurrent()

            viewModel.discardUnpushed(SyncStatus(localCommit = "other", upstreamCommit = "remote"))
            runCurrent()
            assertEquals(DiscardState(running = true), viewModel.discardState.value)
            remote.complete(Unit)
            advanceUntilIdle()

            assertEquals(listOf(status), discards)
            assertEquals(DiscardState(done = true), viewModel.discardState.value)
        }

    @Test
    fun `a discard closes the panel when the entries cannot be read again after it`() =
        runTest(dispatcher) {
            mockkStatic(Log::class)
            every { Log.w(any(), any<String>(), any()) } returns 0
            try {
                val passStore = PassStoreImpl({ throw IOException("storage is gone") }, dispatcher)
                val viewModel = SyncPanelViewModel(FakeGitSync(tempDir), passStore)

                viewModel.discardUnpushed(status)
                advanceUntilIdle()

                assertEquals(DiscardState(done = true), viewModel.discardState.value)
            } finally {
                unmockkStatic(Log::class)
            }
        }

    private companion object {
        const val REMOTE_ENTRY = "github.com/alice.gpg"
        const val UNPUSHED_ENTRY = "gitlab.com/alice.gpg"
    }
}
