// SPDX-License-Identifier: GPL-3.0-or-later
package com.zangetsu101.pass.update

import android.content.Intent
import com.zangetsu101.pass.preferences.AppPreferences
import com.zangetsu101.pass.testing.foregroundScope
import com.zangetsu101.pass.testing.testAppPreferences
import io.mockk.mockk
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.TestResult
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import java.io.File
import java.io.IOException
import kotlin.time.Duration.Companion.hours

@OptIn(ExperimentalCoroutinesApi::class)
class UpdateManagerTest {
    @TempDir
    lateinit var dir: File

    private val http = FakeUpdateHttp(bufferSize = 100)
    private val installer = FakeApkInstaller()
    private val clock = FakeClock(1_800_000_000_000L)
    private val stableInstall = InstalledVersion(4, "0.3.0")
    private val stable = release(26112800, apkSizeBytes = 400)
    private val nightly = release(26112814, prerelease = true)
    private val apkBytes = ByteArray(400) { it.toByte() }
    private val updatesDir get() = File(dir, "updates")

    private lateinit var prefs: AppPreferences

    private fun TestScope.manager(
        installed: InstalledVersion = stableInstall,
        scope: CoroutineScope = foregroundScope(),
    ) = UpdateManager(
        releaseSource = GitHubReleaseSource(http),
        downloader = ApkDownloader(http, updatesDir, UnconfinedTestDispatcher(testScheduler)),
        installer = installer,
        preferences = prefs,
        installed = installed,
        clock = clock,
        scope = scope,
    )

    /** Runs [body] with fresh preferences in [dir]. */
    private fun runUpdateTest(body: suspend TestScope.() -> Unit): TestResult =
        runTest {
            prefs = testAppPreferences(dir)
            body()
        }

    /** Publishes [releases] and returns a manager whose manual check found [offered]. */
    private suspend fun TestScope.offering(
        offered: AppRelease,
        vararg releases: AppRelease = arrayOf(offered),
        installed: InstalledVersion = stableInstall,
    ): UpdateManager {
        http.publishOnGitHub(*releases, apk = apkBytes)
        val manager = manager(installed)
        manager.checkNow().join()
        manager.awaitState { it.available?.release == offered }
        return manager
    }

    private suspend fun UpdateManager.awaitState(predicate: (UpdateState) -> Boolean): UpdateState = state.first(predicate)

    private fun advanceClock(hours: Int) {
        clock.nowMs += hours.hours.inWholeMilliseconds
    }

    @Test
    fun `a check that finds a release shows the banner and records the time`() =
        runUpdateTest {
            http.publishOnGitHub(stable)
            val manager = manager()

            manager.checkNow().join()

            val state = manager.awaitState { it.available != null && it.check != CheckStatus.Checking }
            assertEquals(stable, state.available?.release)
            assertTrue(state.showBanner)
            assertFalse(state.showSettingsDot)
            assertEquals(CheckStatus.Idle, state.check)
            assertEquals(1_800_000_000_000L, prefs.lastUpdateCheckEpochMs.first())
        }

    @Test
    fun `a check without a newer release reports up to date`() =
        runUpdateTest {
            http.publishOnGitHub(release(3))
            val manager = manager()

            manager.checkNow().join()

            val state = manager.awaitState { it.check == CheckStatus.UpToDate }
            assertNull(state.available)
            assertFalse(state.showBanner)
        }

    @Test
    fun `a check without an update removes the release that the last check found`() =
        runUpdateTest {
            val manager = offering(stable)
            http.publishOnGitHub(release(3))

            manager.checkNow().join()

            val state = manager.awaitState { it.check == CheckStatus.UpToDate }
            assertNull(state.available)
            assertNull(prefs.knownUpdateJson.first())
        }

    @Test
    fun `the automatic check runs on the first app open`() =
        runUpdateTest {
            http.publishOnGitHub(stable)
            val manager = manager()

            manager.checkIfDue().join()

            assertEquals(stable, manager.awaitState { it.available != null }.available?.release)
            assertEquals(1_800_000_000_000L, prefs.lastUpdateCheckEpochMs.first())
        }

    @Test
    fun `the automatic check reads the saved channel and waits for its interval`() =
        runUpdateTest {
            http.publishOnGitHub(release(3))
            val manager = manager()
            manager.setChannel(UpdateChannel.NIGHTLY).join()
            http.publishOnGitHub(nightly)

            advanceClock(hours = 1)
            manager.checkIfDue().join()
            assertNull(manager.awaitState { it.channel == UpdateChannel.NIGHTLY }.available)
            assertEquals(1_800_000_000_000L, prefs.lastUpdateCheckEpochMs.first())

            advanceClock(hours = 24)
            manager.checkIfDue().join()
            assertEquals(nightly, manager.awaitState { it.available != null }.available?.release)
            assertEquals(1_800_090_000_000L, prefs.lastUpdateCheckEpochMs.first())
        }

    @Test
    fun `the manual check ignores the interval`() =
        runUpdateTest {
            http.listReleases()
            val manager = manager()
            manager.checkNow().join()
            http.publishOnGitHub(stable)

            manager.checkNow().join()

            assertEquals(stable, manager.awaitState { it.available != null }.available?.release)
        }

    @Test
    fun `the automatic check reuses a check that runs`() =
        runUpdateTest {
            http.publishOnGitHub(stable)
            val gate = http.hold("$GITHUB_API/releases?per_page=30")
            val manager = manager()

            val first = manager.checkIfDue()
            advanceUntilIdle()
            val second = manager.checkIfDue()

            assertSame(first, second)
            gate.complete(Unit)
            second.join()
            assertEquals(stable, manager.awaitState { it.available != null }.available?.release)
        }

    @Test
    fun `the manual check cancels a check that runs`() =
        runUpdateTest {
            http.publishOnGitHub(stable)
            http.hold("$GITHUB_API/releases?per_page=30")
            val manager = manager()
            val automatic = manager.checkIfDue()
            advanceUntilIdle()

            manager.checkNow()
            advanceUntilIdle()

            assertTrue(automatic.isCancelled)
        }

    @Test
    fun `a channel change cancels a check that runs`() =
        runUpdateTest {
            http.publishOnGitHub(stable, nightly)
            val gate = http.hold("$GITHUB_API/releases?per_page=30")
            val manager = manager()
            val automatic = manager.checkIfDue()
            advanceUntilIdle()

            manager.setChannel(UpdateChannel.NIGHTLY)
            advanceUntilIdle()

            assertTrue(automatic.isCancelled)
            gate.complete(Unit)
            assertEquals(nightly, manager.awaitState { it.available != null }.available?.release)
        }

    @Test
    fun `a channel change is saved even when a manual check cancels it`() =
        runUpdateTest {
            val manager = manager(scope = foregroundScope(UnconfinedTestDispatcher(testScheduler)))

            val change = manager.setChannel(UpdateChannel.NIGHTLY)
            manager.checkNow()
            advanceUntilIdle()

            assertTrue(change.isCancelled)
            assertEquals("nightly", prefs.updateChannel.first())
        }

    @Test
    fun `the automatic check fails silently and records no check time`() =
        runUpdateTest {
            http.goOffline()
            val manager = manager()

            manager.checkIfDue().join()

            assertEquals(CheckStatus.Idle, manager.awaitState { it.check != CheckStatus.Checking }.check)
            assertEquals(0L, prefs.lastUpdateCheckEpochMs.first())
        }

    @ParameterizedTest(name = "GitHub status {0} on the release list shows \"{1}\"")
    @CsvSource("403, rate limited", "429, rate limited", "404, offline", "500, offline")
    fun `the manual check shows why GitHub refused it`(
        status: Int,
        message: String,
    ) = runUpdateTest {
        http.status("$GITHUB_API/releases?per_page=30", status)
        val manager = manager()
        manager.setChannel(UpdateChannel.NIGHTLY).join()

        assertEquals(CheckStatus.Failed(message), manager.awaitState { it.check is CheckStatus.Failed }.check)
    }

    @Test
    fun `the manual check shows offline without a network`() =
        runUpdateTest {
            http.goOffline()
            val manager = manager()

            manager.checkNow().join()

            assertEquals(CheckStatus.Failed("offline"), manager.awaitState { it.check is CheckStatus.Failed }.check)
        }

    @Test
    fun `the manual check shows check failed for a response that it cannot read`() =
        runUpdateTest {
            http.text("$GITHUB_API/releases?per_page=30", "<html>", GITHUB_JSON)
            val manager = manager()

            manager.checkNow().join()

            assertEquals(CheckStatus.Failed("check failed"), manager.awaitState { it.check is CheckStatus.Failed }.check)
        }

    @Test
    fun `dismissing the banner leaves a dot until a newer release appears`() =
        runUpdateTest {
            val manager = offering(stable)

            manager.dismissBanner()

            val dismissed = manager.awaitState { it.dismissedVersionCode == stable.versionCode }
            assertFalse(dismissed.showBanner)
            assertTrue(dismissed.showSettingsDot)

            val newer = release(26113000)
            http.publishOnGitHub(stable, newer)
            manager.checkNow().join()

            val shown = manager.awaitState { it.available?.release == newer }
            assertTrue(shown.showBanner)
            assertFalse(shown.showSettingsDot)
        }

    @Test
    fun `a dismissed banner stays hidden after a restart`() =
        runUpdateTest {
            val manager = offering(stable)
            manager.dismissBanner()
            manager.awaitState { it.dismissedVersionCode == stable.versionCode }

            val restarted = manager().awaitState { it.available != null }

            assertFalse(restarted.showBanner)
            assertTrue(restarted.showSettingsDot)
        }

    @Test
    fun `the banner shows a download after a dismiss`() =
        runUpdateTest {
            val manager = offering(stable)
            manager.dismissBanner()
            manager.awaitState { it.dismissedVersionCode == stable.versionCode }
            http.hold(stable.apkUrl, afterBytes = 100)

            manager.startUpdate()

            assertTrue(manager.awaitState { it.download is DownloadStatus.Downloading }.showBanner)
        }

    @Test
    fun `switching to nightly checks at once and offers the prerelease`() =
        runUpdateTest {
            http.publishOnGitHub(nightly)
            val manager = manager()
            manager.checkNow().join()
            manager.awaitState { it.check == CheckStatus.UpToDate }

            manager.setChannel(UpdateChannel.NIGHTLY).join()

            val state = manager.awaitState { it.available != null }
            assertEquals(UpdateChannel.NIGHTLY, state.channel)
            assertEquals(nightly, state.available?.release)
        }

    @Test
    fun `switching back to stable drops the nightly release that the last check found`() =
        runUpdateTest {
            http.publishOnGitHub(nightly)
            val manager = manager()
            manager.setChannel(UpdateChannel.NIGHTLY).join()
            manager.awaitState { it.available != null }

            http.goOffline()
            manager.setChannel(UpdateChannel.STABLE).join()

            val state = manager.awaitState { it.channel == UpdateChannel.STABLE && it.check is CheckStatus.Failed }
            assertNull(state.available)
        }

    @Test
    fun `a nightly build on stable waits for a stable release with a higher versionCode`() =
        runUpdateTest {
            http.publishOnGitHub(stable)
            val manager = manager(installed = InstalledVersion(nightly.versionCode, nightly.versionName))

            manager.checkNow().join()

            val waiting = manager.awaitState { it.check == CheckStatus.UpToDate }
            assertTrue(waiting.waitingForStable)
            assertNull(waiting.available)

            val nextStable = release(26113000)
            http.publishOnGitHub(stable, nextStable)
            manager.checkNow().join()

            val offered = manager.awaitState { it.available != null }
            assertEquals(nextStable, offered.available?.release)
            assertFalse(offered.waitingForStable)
        }

    @Test
    fun `a nightly build on nightly does not wait for stable`() =
        runUpdateTest {
            http.publishOnGitHub(stable)
            val manager = manager(installed = InstalledVersion(nightly.versionCode, nightly.versionName))

            manager.setChannel(UpdateChannel.NIGHTLY).join()

            val state = manager.awaitState { it.channel == UpdateChannel.NIGHTLY && it.check == CheckStatus.UpToDate }
            assertFalse(state.waitingForStable)
        }

    @Test
    fun `the last result survives a restart`() =
        runUpdateTest {
            offering(stable)

            assertEquals(stable, manager().awaitState { it.available != null }.available?.release)
        }

    @Test
    fun `notes from multiple skipped releases survive a restart`() =
        runUpdateTest {
            val v04 = release(26110100, versionName = "0.4.0").copy(notes = "## What's changed\n\n- a")
            val v05 = release(26111500, versionName = "0.5.0").copy(notes = "## What's changed\n\n- b")
            val v06 = release(26112800, versionName = "0.6.0").copy(notes = "## What's changed\n\n- c")
            offering(v06, v04, v05, v06)

            val restored = manager().awaitState { it.available != null }.available

            assertEquals(v06, restored?.release)
            assertEquals(
                listOf(
                    VersionNotes(v06.versionCode, "0.6.0", "## What's changed\n\n- c"),
                    VersionNotes(v05.versionCode, "0.5.0", "## What's changed\n\n- b"),
                    VersionNotes(v04.versionCode, "0.4.0", "## What's changed\n\n- a"),
                ),
                restored?.notes,
            )
        }

    @Test
    fun `cached notes drop versions already installed after an intermediate upgrade`() =
        runUpdateTest {
            val v04 = release(26110100, versionName = "0.4.0").copy(notes = "- a")
            val v05 = release(26111500, versionName = "0.5.0").copy(notes = "- b")
            val v06 = release(26112800, versionName = "0.6.0").copy(notes = "- c")
            offering(v06, v04, v05, v06)

            val upgraded = manager(installed = InstalledVersion(v05.versionCode, v05.versionName))
            val restored = upgraded.awaitState { it.available != null }.available

            assertEquals(v06, restored?.release)
            assertEquals(listOf(VersionNotes(v06.versionCode, "0.6.0", "- c")), restored?.notes)
        }

    @Test
    fun `a cached release from an earlier app version still decodes`() =
        runUpdateTest {
            val legacyRelease = stable.copy(notes = "## What's changed\n\n- legacy")
            val legacyJson = Json.encodeToString(AppRelease.serializer(), legacyRelease)
            prefs.setUpdateCheckResult(1_800_000_000_000L, legacyJson)
            prefs.setDismissedUpdateVersionCode(1)

            val restored = manager().awaitState { it.dismissedVersionCode == 1L }.available

            assertEquals(
                AvailableUpdate(
                    release = legacyRelease,
                    notes = listOf(VersionNotes(legacyRelease.versionCode, legacyRelease.versionName, "## What's changed\n\n- legacy")),
                ),
                restored,
            )
        }

    @Test
    fun `the last result disappears after a restart once that release is installed`() =
        runUpdateTest {
            val manager = offering(stable)
            manager.dismissBanner()
            manager.awaitState { it.dismissedVersionCode == stable.versionCode }

            val updated = manager(installed = InstalledVersion(stable.versionCode, stable.versionName))

            assertNull(updated.awaitState { it.dismissedVersionCode == stable.versionCode }.available)
        }

    @Test
    fun `the last result disappears after a restart when a newer release is installed`() =
        runUpdateTest {
            val manager = offering(stable)
            manager.dismissBanner()
            manager.awaitState { it.dismissedVersionCode == stable.versionCode }

            val newer = manager(installed = InstalledVersion(stable.versionCode + 1, "0.5.0"))

            assertNull(newer.awaitState { it.dismissedVersionCode == stable.versionCode }.available)
        }

    @Test
    fun `a stored release that the app cannot read offers nothing`() =
        runUpdateTest {
            prefs.setUpdateCheckResult(1_800_000_000_000L, "{\"versionCode\":")
            prefs.setDismissedUpdateVersionCode(1)

            val state = manager().awaitState { it.dismissedVersionCode == 1L }

            assertNull(state.available)
        }

    @Test
    fun `an update asks for the install permission before it downloads`() =
        runUpdateTest {
            installer.canInstall = false
            val manager = offering(stable)

            manager.startUpdate()

            val asking = manager.awaitState { it.askInstallPermission }
            assertEquals(DownloadStatus.Idle, asking.download)
            assertFalse(updatesDir.exists())

            installer.canInstall = true
            manager.onInstallPermissionResult()

            val state = manager.awaitState { it.download == DownloadStatus.Installing }
            assertFalse(state.askInstallPermission)
            assertArrayEquals(apkBytes, installer.installed.single().readBytes())
        }

    @Test
    fun `a denied install permission closes the prompt and downloads nothing`() =
        runUpdateTest {
            installer.canInstall = false
            val manager = offering(stable)
            manager.startUpdate()
            manager.awaitState { it.askInstallPermission }

            manager.onInstallPermissionResult()

            val state = manager.awaitState { !it.askInstallPermission }
            assertEquals(DownloadStatus.Idle, state.download)
            assertFalse(updatesDir.exists())
        }

    @Test
    fun `closing the install permission prompt downloads nothing`() =
        runUpdateTest {
            installer.canInstall = false
            val manager = offering(stable)
            manager.startUpdate()
            manager.awaitState { it.askInstallPermission }

            manager.dismissInstallPermission()

            val state = manager.awaitState { !it.askInstallPermission }
            assertEquals(DownloadStatus.Idle, state.download)
            assertFalse(updatesDir.exists())
        }

    @Test
    fun `an update without a release does nothing`() =
        runUpdateTest {
            http.listReleases()
            installer.canInstall = false
            val manager = manager()
            manager.checkNow().join()
            manager.awaitState { it.check == CheckStatus.UpToDate }

            manager.startUpdate()
            advanceUntilIdle()

            assertFalse(manager.state.value.askInstallPermission)
            assertEquals(DownloadStatus.Idle, manager.state.value.download)
        }

    @Test
    fun `a download shows its progress in whole percent`() =
        runUpdateTest {
            val manager = offering(stable)
            val gate = http.hold(stable.apkUrl, afterBytes = 100)

            manager.startUpdate()

            assertEquals(
                DownloadStatus.Downloading(25),
                manager
                    .awaitState {
                        it.download is DownloadStatus.Downloading &&
                            it.download != DownloadStatus.Downloading(0)
                    }.download,
            )
            gate.complete(Unit)
            manager.awaitState { it.download == DownloadStatus.Installing }
        }

    @Test
    fun `a second update during a download does not start another download`() =
        runUpdateTest {
            val manager = offering(stable)
            val gate = http.hold(stable.apkUrl, afterBytes = 100)
            manager.startUpdate()
            manager.awaitState { it.download == DownloadStatus.Downloading(25) }

            manager.startUpdate()
            advanceUntilIdle()
            gate.complete(Unit)

            manager.awaitState { it.download == DownloadStatus.Installing }
            assertEquals(1, installer.installed.size)
        }

    @Test
    fun `cancelling a download hides it and deletes the APK`() =
        runUpdateTest {
            val manager = offering(stable)
            http.hold(stable.apkUrl, afterBytes = 100)
            manager.startUpdate()
            manager.awaitState { it.download == DownloadStatus.Downloading(25) }

            manager.cancelDownload()
            advanceUntilIdle()

            assertEquals(DownloadStatus.Idle, manager.state.value.download)
            assertEquals(emptyList<String>(), updatesDir.list()!!.toList())
        }

    @Test
    fun `a verified APK goes to the installer`() =
        runUpdateTest {
            val manager = offering(stable)

            manager.startUpdate()

            manager.awaitState { it.download == DownloadStatus.Installing }
            assertArrayEquals(apkBytes, installer.installed.single().readBytes())
        }

    @Test
    fun `a checksum mismatch discards the APK and retry downloads again`() =
        runUpdateTest {
            val manager = offering(stable)
            http.serve(stable, apkBytes, hashedBytes = "tampered".toByteArray())

            manager.startUpdate()

            val failed = manager.awaitState { it.download is DownloadStatus.Failed }
            assertEquals(DownloadStatus.Failed("sha-256 mismatch · apk discarded"), failed.download)
            assertTrue(failed.showBanner)
            assertEquals(emptyList<File>(), installer.installed)
            assertEquals(emptyList<String>(), updatesDir.list()!!.toList())

            http.serve(stable, apkBytes)
            manager.startUpdate()

            manager.awaitState { it.download == DownloadStatus.Installing }
            assertArrayEquals(apkBytes, installer.installed.single().readBytes())
        }

    @Test
    fun `a failed download shows an error that closing hides`() =
        runUpdateTest {
            val manager = offering(stable)
            http.brokenFile(stable.apkUrl, apkBytes, sentBytes = 200)
            manager.startUpdate()
            assertEquals(
                DownloadStatus.Failed("download failed · apk discarded"),
                manager.awaitState { it.download is DownloadStatus.Failed }.download,
            )

            manager.clearDownloadError()

            assertEquals(DownloadStatus.Idle, manager.awaitState { it.download !is DownloadStatus.Failed }.download)
        }

    @Test
    fun `a channel change hides a download error`() =
        runUpdateTest {
            val manager = offering(stable)
            http.brokenFile(stable.apkUrl, apkBytes, sentBytes = 200)
            manager.startUpdate()
            manager.awaitState { it.download is DownloadStatus.Failed }

            manager.setChannel(UpdateChannel.NIGHTLY)

            assertEquals(DownloadStatus.Idle, manager.awaitState { it.download !is DownloadStatus.Failed }.download)
        }

    @Test
    fun `an installer that fails shows install failed`() =
        runUpdateTest {
            installer.failure = IOException("session failed")
            val manager = offering(stable)

            manager.startUpdate()

            assertEquals(DownloadStatus.Failed("install failed"), manager.awaitState { it.download is DownloadStatus.Failed }.download)
        }

    @Test
    fun `install results move the download state`() =
        runUpdateTest {
            val manager = manager()
            val confirmation = mockk<Intent>()

            manager.onInstallResult(InstallResult.NeedsConfirmation(confirmation))
            assertSame(confirmation, manager.confirmations.first())

            manager.onInstallResult(InstallResult.Failed("INSTALL_FAILED_UPDATE_INCOMPATIBLE"))
            assertEquals(DownloadStatus.Failed("install failed"), manager.awaitState { it.download is DownloadStatus.Failed }.download)

            manager.onInstallResult(InstallResult.Cancelled)
            assertEquals(DownloadStatus.Idle, manager.awaitState { it.download == DownloadStatus.Idle }.download)
        }

    @Test
    fun `an installed update ends the download state`() =
        runUpdateTest {
            val manager = offering(stable)
            manager.startUpdate()
            manager.awaitState { it.download == DownloadStatus.Installing }

            manager.onInstallResult(InstallResult.Installed)

            assertEquals(DownloadStatus.Idle, manager.awaitState { it.download != DownloadStatus.Installing }.download)
        }
}
