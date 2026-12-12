// SPDX-License-Identifier: GPL-3.0-or-later
package com.zangetsu101.pass.onboarding

import android.content.Context
import com.zangetsu101.pass.gitsync.GitSync
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.eclipse.jgit.lib.ProgressMonitor
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.io.File

@OptIn(ExperimentalCoroutinesApi::class)
class CloneProgressViewModelTest {
    private val testDispatcher = UnconfinedTestDispatcher()

    @BeforeEach
    fun setup() {
        Dispatchers.setMain(testDispatcher)
    }

    @AfterEach
    fun teardown() {
        Dispatchers.resetMain()
    }

    @Test
    fun `the clone log shows the git progress tasks in lowercase`() =
        runTest(testDispatcher) {
            val context = mockk<Context> { every { filesDir } returns File("/tmp") }
            val gitSync = mockk<GitSync>()
            coEvery { gitSync.clone(any(), any(), any(), any()) } answers {
                arg<ProgressMonitor>(3).beginTask("Receiving objects", 10)
            }

            val vm = CloneProgressViewModel("https://github.com/user/pass-store.git", context, mockk(), gitSync, mockk(relaxed = true))

            assertEquals(
                listOf(LogEntry.Simple("cloning into 'pass-store'..."), LogEntry.Progress("receiving objects", 0, 10)),
                vm.state.value.logs,
            )
        }
}
