// SPDX-License-Identifier: GPL-3.0-or-later
package com.zangetsu101.pass.onboarding

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.test.core.app.ApplicationProvider
import com.zangetsu101.pass.gitsync.LocalRemote
import com.zangetsu101.pass.gitsync.gitSyncDataStore
import com.zangetsu101.pass.testing.testAppPreferences
import com.zangetsu101.pass.testing.testSshKeyStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class CloneProgressViewModelTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private val testDispatcher = UnconfinedTestDispatcher()
    private lateinit var context: Context
    private lateinit var remote: LocalRemote

    @Before
    fun setup() {
        Dispatchers.setMain(testDispatcher)
        context = ApplicationProvider.getApplicationContext()
        remote = LocalRemote(context)
        remote.publish("web/github.com/alice.gpg", "ciphertext", "initial")
    }

    @After
    fun teardown() {
        try {
            runBlocking { context.gitSyncDataStore.edit { it.clear() } }
            File(context.filesDir, "repo").deleteRecursively()
        } finally {
            remote.close()
            Dispatchers.resetMain()
        }
    }

    @Test
    fun `a clone logs the git progress tasks in lowercase and saves the remote url`() =
        runTest(testDispatcher) {
            val preferences = testAppPreferences(tempFolder.root)
            val remoteUrl = remote.uri.removeSuffix("/")

            val vm = CloneProgressViewModel(remoteUrl, context, testSshKeyStore(), remote.gitSync(), preferences)
            val state = vm.state.first { !it.cloning }

            assertTrue(state.cloneComplete)
            assertNull(state.cloneError)
            assertEquals(LogEntry.Simple("cloning into '${remote.directory.name}'..."), state.logs.first())
            val progress = state.logs.drop(1).map { it as LogEntry.Progress }
            assertEquals(
                listOf(
                    "remote: counting objects",
                    "remote: finding sources",
                    "remote: getting sizes",
                    "receiving objects",
                    "updating references",
                    "checking out files",
                ),
                progress.map { it.name },
            )
            // One commit, three trees and one blob.
            assertEquals(LogEntry.Progress("receiving objects", 5, 5), progress[3])
            assertTrue(File(context.filesDir, "repo/web/github.com/alice.gpg").isFile)
            assertEquals(remoteUrl, preferences.remoteUrl.first())
        }

    @Test
    fun `a clone of a missing repository shows that the remote repository is not found`() =
        runTest(testDispatcher) {
            val missingUrl = File(context.filesDir, "missing").toURI().toString()

            val vm = CloneProgressViewModel(missingUrl, context, testSshKeyStore(), remote.gitSync(), testAppPreferences(tempFolder.root))
            val state = vm.state.first { !it.cloning }

            assertFalse(state.cloneComplete)
            assertEquals("remote repository not found. check the url and that your key has access.", state.cloneError)
        }
}
