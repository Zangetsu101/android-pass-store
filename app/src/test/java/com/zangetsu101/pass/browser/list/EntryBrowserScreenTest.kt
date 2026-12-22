// SPDX-License-Identifier: GPL-3.0-or-later
package com.zangetsu101.pass.browser.list

import android.app.Application
import android.content.Intent
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.core.content.IntentCompat
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.test.core.app.ApplicationProvider
import com.zangetsu101.pass.gitsync.EntryChange
import com.zangetsu101.pass.gitsync.EntryChangeAction
import com.zangetsu101.pass.gitsync.SyncError
import com.zangetsu101.pass.gitsync.SyncState
import com.zangetsu101.pass.gitsync.SyncStatus
import com.zangetsu101.pass.gitsync.TrackedBranch
import com.zangetsu101.pass.gitsync.UnpushedCommit
import com.zangetsu101.pass.preferences.AppPreferences
import com.zangetsu101.pass.testing.TestPassStore
import com.zangetsu101.pass.update.ApkDownloader
import com.zangetsu101.pass.update.FakeApkInstaller
import com.zangetsu101.pass.update.FakeClock
import com.zangetsu101.pass.update.FakeUpdateHttp
import com.zangetsu101.pass.update.GitHubReleaseSource
import com.zangetsu101.pass.update.InstalledVersion
import com.zangetsu101.pass.update.UpdateManager
import com.zangetsu101.pass.update.UpdateViewModel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File

@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class EntryBrowserScreenTest {
    @get:Rule val tempDir = TemporaryFolder()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
    private val store by lazy { TestPassStore(File(tempDir.root, "store"), scope, Dispatchers.Unconfined) }
    private val preferences by lazy {
        AppPreferences(PreferenceDataStoreFactory.create(scope = scope) { File(tempDir.root, "app_prefs.preferences_pb") })
    }

    @After
    fun tearDown() {
        scope.cancel()
    }

    @Test
    fun `the user reviews the unpushed commits and discards them in two steps`() =
        runComposeUiTest {
            store.addFile("work/root.gpg")
            store.git.discardAnswer = { check(File(store.root, "work/root.gpg").delete()) }
            showBrowser(conflict(ROOT_ADDED, ALICE_EDITED))
            waitUntil { showsEntry("root") }

            onNodeWithText("review").performClick()
            onNodeWithText("github.com/alice changed on main and on origin/main.").assertIsDisplayed()
            onNodeWithText("unpushed commits (2)").assertIsDisplayed()
            onNodeWithText("github.com/alice").assertIsDisplayed()
            onNodeWithText("edited").assertIsDisplayed()
            onNodeWithText("work/root").assertIsDisplayed()
            onNodeWithText("added").assertIsDisplayed()
            onAllNodesWithText("conflict").assertCountEquals(1)

            onNodeWithText("discard 2 commits").performClick()
            onNodeWithText("you lose all 2 commits. you cannot undo this.").assertIsDisplayed()

            onNodeWithText("yes, discard").performClick()
            waitUntil { !showsEntry("root") }
            onNodeWithText("unpushed commits (2)").assertDoesNotExist()
        }

    @Test
    fun `the user keeps the unpushed commit`() =
        runComposeUiTest {
            showBrowser(conflict(ALICE_EDITED))
            onNodeWithText("review").performClick()
            onNodeWithText("conflict").assertIsDisplayed()

            onNodeWithText("discard 1 commit").performClick()
            onNodeWithText("you lose 1 commit. you cannot undo this.").assertIsDisplayed()
            onNodeWithText("keep").performClick()
            onNodeWithText("to use origin/main, discard your unpushed commits.").assertIsDisplayed()
            onNodeWithText("not now").performClick()

            waitForIdle()
            onNodeWithText("unpushed commits (1)").assertDoesNotExist()
        }

    @Test
    fun `the user can discard again after a failure`() =
        runComposeUiTest {
            var attempts = 0
            store.git.discardAnswer = { if (++attempts == 1) throw SyncError.DiscardRejected }
            showBrowser(conflict(ROOT_ADDED, ALICE_EDITED))

            onNodeWithText("review").performClick()
            onNodeWithText("discard 2 commits").performClick()
            onNodeWithText("yes, discard").performClick()

            waitForIdle()
            onNodeWithText("could not discard. sync again, then try again.").assertIsDisplayed()
            onNodeWithText("discard 2 commits").performClick()
            onNodeWithText("yes, discard").performClick()

            waitForIdle()
            onNodeWithText("unpushed commits (2)").assertDoesNotExist()
        }

    @Test
    fun `the user shares the ssh key after a rejected push`() =
        runComposeUiTest {
            runBlocking { preferences.setSshPublicKey("ssh-ed25519 AAAA alice") }
            showBrowser(SyncState(error = SyncError.PushRejected))

            onNodeWithText("share key").performClick()

            val chooser = shadowOf(ApplicationProvider.getApplicationContext<Application>()).nextStartedActivity
            val send = checkNotNull(IntentCompat.getParcelableExtra(chooser, Intent.EXTRA_INTENT, Intent::class.java))
            assertEquals(Intent.ACTION_SEND, send.action)
            assertEquals("ssh-ed25519 AAAA alice", send.getStringExtra(Intent.EXTRA_TEXT))
        }

    private fun ComposeUiTest.showsEntry(name: String) = onAllNodesWithText(name, substring = true).fetchSemanticsNodes().isNotEmpty()

    private fun ComposeUiTest.showBrowser(sync: SyncState) {
        store.git.syncState.value = sync
        val viewModel = EntryBrowserViewModel("", store.passStore, store.git, preferences, Dispatchers.Unconfined)
        val http = FakeUpdateHttp()
        val updateManager =
            UpdateManager(
                releaseSource = GitHubReleaseSource(http),
                downloader = ApkDownloader(http, File(tempDir.root, "updates"), Dispatchers.Unconfined),
                installer = FakeApkInstaller(),
                preferences = preferences,
                installed = InstalledVersion(1, "1.0.0"),
                clock = FakeClock(0),
                scope = scope,
            )
        setContent {
            EntryBrowserScreen(
                viewModel = viewModel,
                updateViewModel = UpdateViewModel(updateManager),
                onOpenEntry = {},
                onOpenSettings = {},
                onNewEntry = {},
                addedPath = null,
                onAddedPathHandled = {},
            )
        }
    }

    private companion object {
        val ROOT_ADDED = UnpushedCommit(listOf(EntryChange("work/root", EntryChangeAction.ADDED)))
        val ALICE_EDITED = UnpushedCommit(listOf(EntryChange("github.com/alice", EntryChangeAction.EDITED)))

        fun conflict(vararg unpushed: UnpushedCommit) =
            SyncState(
                status =
                    SyncStatus(
                        localCommit = "local",
                        tracked = TrackedBranch("main", "origin/main", "remote"),
                        unpushed = unpushed.toList(),
                    ),
                error = SyncError.Conflict(listOf("github.com/alice")),
            )
    }
}
