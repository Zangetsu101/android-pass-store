// SPDX-License-Identifier: GPL-3.0-or-later
package com.zangetsu101.pass.update

import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import com.zangetsu101.pass.preferences.AppPreferences
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class UpdateSheetsTest {
    @get:Rule val tempDir = TemporaryFolder()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
    private val preferences by lazy {
        AppPreferences(PreferenceDataStoreFactory.create(scope = scope) { File(tempDir.root, "app_prefs.preferences_pb") })
    }

    @After
    fun tearDown() {
        scope.cancel()
    }

    @Test
    fun `the release notes sheet shows notes from all skipped versions newest first`() =
        runComposeUiTest {
            val http = FakeUpdateHttp()
            val v04 = release(26110100, versionName = "0.4.0").copy(notes = "## What's changed\n\n- fix in 0.4")
            val v05 = release(26111500, versionName = "0.5.0").copy(notes = "## What's changed\n\n- fix in 0.5")
            val v06 = release(26112800, versionName = "0.6.0").copy(notes = "## What's changed\n\n- fix in 0.6")
            http.publishOnGitHub(v04, v05, v06)

            openNotesSheet(http)

            onNodeWithText("v0.6.0 · release notes").assertIsDisplayed()
            val orderedLabels = listOf("v0.6.0", "- fix in 0.6", "v0.5.0", "- fix in 0.5", "v0.4.0", "- fix in 0.4")
            val tops =
                orderedLabels.map { label ->
                    val node = onNodeWithText(label)
                    node.assertIsDisplayed()
                    node.getUnclippedBoundsInRoot().top
                }
            tops.zipWithNext().forEach { (above, below) ->
                assertTrue("Expected $above < $below for newest-first order", above < below)
            }
        }

    @Test
    fun `the release notes sheet omits per-version header and keeps notes verbatim when only one release is newer`() =
        runComposeUiTest {
            val http = FakeUpdateHttp()
            val v04 = release(26110100, versionName = "0.4.0").copy(notes = "## What's changed\n\n- only fix")
            http.publishOnGitHub(v04)

            openNotesSheet(http)

            onNodeWithText("v0.4.0 · release notes").assertIsDisplayed()
            onNodeWithText("## What's changed\n\n- only fix").assertIsDisplayed()
            onNodeWithText("v0.4.0").assertDoesNotExist()
        }

    @Test
    fun `the release notes sheet caps displayed versions at five newest`() =
        runComposeUiTest {
            val http = FakeUpdateHttp()
            val releases =
                (1L..6L).map { n ->
                    release(26110000 + n, versionName = "0.$n.0").copy(notes = "- change $n")
                }
            http.publishOnGitHub(*releases.toTypedArray())

            openNotesSheet(http)

            onNodeWithText("v0.6.0 · release notes").assertIsDisplayed()
            onNodeWithText("- change 6").assertIsDisplayed()
            onNodeWithText("v0.2.0").performScrollTo().assertIsDisplayed()
            onNodeWithText("- change 2").performScrollTo().assertIsDisplayed()
            onNodeWithText("v0.1.0").assertDoesNotExist()
            onNodeWithText("- change 1").assertDoesNotExist()
        }

    @Test
    fun `the release notes sheet shows fallback text when a single release has blank notes`() =
        runComposeUiTest {
            val http = FakeUpdateHttp()
            val v04 = release(26110100, versionName = "0.4.0").copy(notes = "")
            http.publishOnGitHub(v04)

            openNotesSheet(http)

            onNodeWithText("v0.4.0 · release notes").assertIsDisplayed()
            onNodeWithText("no release notes").assertIsDisplayed()
            onNodeWithText("v0.4.0").assertDoesNotExist()
        }

    @Test
    fun `the release notes sheet strips only leading What's changed headings across multiple releases`() =
        runComposeUiTest {
            val http = FakeUpdateHttp()
            val v04 = release(26110100, versionName = "0.4.0").copy(notes = "## What’s Changed\n- curly heading")
            val v05 = release(26110200, versionName = "0.5.0").copy(notes = "## Highlights\n\n- custom heading")
            val v06 = release(26110300, versionName = "0.6.0").copy(notes = "## What's changed in 0.6\n\n- suffixed heading")
            val v07 = release(26110400, versionName = "0.7.0").copy(notes = "Summary.\n\n## What's changed\n- mid-body heading")
            http.publishOnGitHub(v04, v05, v06, v07)

            openNotesSheet(http)

            onNodeWithText("Summary.\n\n## What's changed\n- mid-body heading").performScrollTo().assertIsDisplayed()
            onNodeWithText("## What's changed in 0.6\n\n- suffixed heading").performScrollTo().assertIsDisplayed()
            onNodeWithText("## Highlights\n\n- custom heading").performScrollTo().assertIsDisplayed()
            onNodeWithText("- curly heading").performScrollTo().assertIsDisplayed()
        }

    @Test
    fun `the release notes sheet shows fallback text when an update carries no note entries`() =
        runComposeUiTest {
            val http = FakeUpdateHttp()
            val v04 = release(26110100, versionName = "0.4.0")
            val manager =
                UpdateManager(
                    releaseSource = GitHubReleaseSource(http),
                    downloader = ApkDownloader(http, File(tempDir.root, "updates"), Dispatchers.Unconfined),
                    installer = FakeApkInstaller(),
                    preferences = preferences,
                    installed = InstalledVersion(4, "0.3.0"),
                    clock = FakeClock(1_800_000_000_000L),
                    scope = scope,
                )

            setContent {
                UpdateSheets(
                    state =
                        UpdateState(
                            installed = InstalledVersion(4, "0.3.0"),
                            available = AvailableUpdate(release = v04, notes = emptyList()),
                        ),
                    viewModel = UpdateViewModel(manager),
                    notesOpen = true,
                    onCloseNotes = {},
                )
            }

            onNodeWithText("v0.4.0 · release notes").assertIsDisplayed()
            onNodeWithText("no release notes").assertIsDisplayed()
            onNodeWithText("v0.4.0").assertDoesNotExist()
        }

    @Test
    fun `the release notes sheet shows fallback text when a release has blank notes`() =
        runComposeUiTest {
            val http = FakeUpdateHttp()
            val v04 = release(26110100, versionName = "0.4.0").copy(notes = "## What's changed")
            val v05 = release(26111500, versionName = "0.5.0").copy(notes = "- has notes")
            http.publishOnGitHub(v04, v05)

            openNotesSheet(http)

            onNodeWithText("v0.5.0").assertIsDisplayed()
            onNodeWithText("- has notes").assertIsDisplayed()
            onNodeWithText("v0.4.0").assertIsDisplayed()
            onNodeWithText("no release notes").assertIsDisplayed()
        }

    @Test
    fun `the release notes sheet includes both nightly and stable notes when crossing stable on nightly`() =
        runComposeUiTest {
            val http = FakeUpdateHttp()
            val stable = release(26111000, versionName = "0.4.0").copy(notes = "## What's changed\n\n- stable release")
            val nightly =
                release(26111500, prerelease = true, versionName = "0.4.0-nightly.26111500")
                    .copy(notes = "## What's changed\n\n- nightly commit")
            http.publishOnGitHub(stable, nightly)

            openNotesSheet(http, channel = UpdateChannel.NIGHTLY)

            onNodeWithText("v0.4.0-nightly.26111500 · release notes").assertIsDisplayed()
            onNodeWithText("v0.4.0-nightly.26111500").assertIsDisplayed()
            onNodeWithText("- nightly commit").assertIsDisplayed()
            onNodeWithText("v0.4.0").assertIsDisplayed()
            onNodeWithText("- stable release").assertIsDisplayed()
        }

    private fun ComposeUiTest.openNotesSheet(
        http: FakeUpdateHttp,
        channel: UpdateChannel = UpdateChannel.STABLE,
    ) {
        val manager =
            UpdateManager(
                releaseSource = GitHubReleaseSource(http),
                downloader = ApkDownloader(http, File(tempDir.root, "updates"), Dispatchers.Unconfined),
                installer = FakeApkInstaller(),
                preferences = preferences,
                installed = InstalledVersion(4, "0.3.0"),
                clock = FakeClock(1_800_000_000_000L),
                scope = scope,
            )
        val state =
            runBlocking {
                if (channel == UpdateChannel.NIGHTLY) {
                    manager.setChannel(UpdateChannel.NIGHTLY).join()
                } else {
                    manager.checkNow().join()
                }
                manager.state.first { it.available != null }
            }

        setContent {
            UpdateSheets(
                state = state,
                viewModel = UpdateViewModel(manager),
                notesOpen = true,
                onCloseNotes = {},
            )
        }
    }
}
