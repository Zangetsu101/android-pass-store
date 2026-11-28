// SPDX-License-Identifier: GPL-3.0-or-later
package com.zangetsu101.pass.update

import android.content.Intent
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import com.zangetsu101.pass.preferences.AppPreferences
import io.mockk.mockk
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.io.IOException
import kotlin.time.Duration.Companion.hours

@OptIn(ExperimentalCoroutinesApi::class)
class UpdateManagerTest {
    @TempDir
    lateinit var dir: File

    private lateinit var dataScope: CoroutineScope
    private lateinit var prefs: AppPreferences
    private val releases = FakeReleaseSource()
    private val http = FakeUpdateHttp()
    private val installer = FakeApkInstaller()
    private val clock = FakeClock(1_800_000_000_000L)
    private val stableInstall = InstalledVersion(4, "0.3.0")
    private val stable = release(26112800)
    private val nightly = release(26112814, prerelease = true)
    private val apkBytes = "signed apk".toByteArray()

    @BeforeEach
    fun setUp() {
        dataScope = CoroutineScope(Dispatchers.IO + SupervisorJob())
        prefs = AppPreferences(PreferenceDataStoreFactory.create(scope = dataScope, produceFile = { File(dir, "prefs.preferences_pb") }))
    }

    @AfterEach
    fun tearDown() {
        dataScope.cancel()
    }

    private fun TestScope.manager(installed: InstalledVersion = stableInstall) =
        UpdateManager(
            releaseSource = releases,
            downloader = ApkDownloader(http, File(dir, "updates"), UnconfinedTestDispatcher(testScheduler)),
            installer = installer,
            preferences = prefs,
            installed = installed,
            clock = clock,
            scope = backgroundScope,
        )

    private suspend fun UpdateManager.awaitState(predicate: (UpdateState) -> Boolean): UpdateState = state.first(predicate)

    private fun advanceClock(hours: Int) {
        clock.nowMs += hours.hours.inWholeMilliseconds
    }

    @Test
    fun `a check that finds a release shows the banner and records the time`() =
        runTest {
            releases.releases = listOf(stable)
            val manager = manager()

            manager.checkNow().join()

            val state = manager.awaitState { it.available != null && it.check != CheckStatus.Checking }
            assertEquals(stable, state.available)
            assertTrue(state.showBanner)
            assertFalse(state.showSettingsDot)
            assertEquals(CheckStatus.Idle, state.check)
            assertEquals(clock.nowMs, prefs.lastUpdateCheckEpochMs.first())
        }

    @Test
    fun `a check without a newer release reports up to date`() =
        runTest {
            releases.releases = listOf(release(3))
            val manager = manager()

            manager.checkNow().join()

            val state = manager.awaitState { it.check == CheckStatus.UpToDate }
            assertNull(state.available)
            assertFalse(state.showBanner)
        }

    @Test
    fun `the automatic check on stable waits 24 hours after a check that succeeded`() =
        runTest {
            val manager = manager()
            manager.checkIfDue().join()
            assertEquals(1, releases.requestedChannels.size)

            advanceClock(hours = 23)
            manager.checkIfDue().join()
            assertEquals(1, releases.requestedChannels.size)

            advanceClock(hours = 1)
            manager.checkIfDue().join()
            assertEquals(2, releases.requestedChannels.size)
        }

    @Test
    fun `the automatic check on nightly waits 24 hours`() =
        runTest {
            val manager = manager()
            manager.setChannel(UpdateChannel.NIGHTLY).join()
            assertEquals(listOf(UpdateChannel.NIGHTLY), releases.requestedChannels)

            advanceClock(hours = 23)
            manager.checkIfDue().join()
            assertEquals(1, releases.requestedChannels.size)

            advanceClock(hours = 1)
            manager.checkIfDue().join()
            assertEquals(listOf(UpdateChannel.NIGHTLY, UpdateChannel.NIGHTLY), releases.requestedChannels)
        }

    @Test
    fun `the manual check ignores the throttle`() =
        runTest {
            val manager = manager()
            manager.checkNow().join()
            manager.checkNow().join()

            assertEquals(2, releases.requestedChannels.size)
        }

    @Test
    fun `the automatic check fails silently and tries again on the next app open`() =
        runTest {
            releases.failure = IOException("no network")
            val manager = manager()

            manager.checkIfDue().join()

            assertEquals(CheckStatus.Idle, manager.state.value.check)
            assertEquals(0L, prefs.lastUpdateCheckEpochMs.first())
            manager.checkIfDue().join()
            assertEquals(2, releases.requestedChannels.size)
        }

    @Test
    fun `the manual check shows why it failed`() =
        runTest {
            releases.failure = IOException("no network")
            val manager = manager()

            manager.checkNow().join()

            assertEquals(CheckStatus.Failed("offline"), manager.awaitState { it.check is CheckStatus.Failed }.check)
        }

    @Test
    fun `dismissing the banner leaves a dot until a newer release appears`() =
        runTest {
            releases.releases = listOf(stable)
            val manager = manager()
            manager.checkNow().join()
            manager.awaitState { it.available != null }

            manager.dismissBanner()

            val dismissed = manager.awaitState { it.dismissedVersionCode == stable.versionCode }
            assertFalse(dismissed.showBanner)
            assertTrue(dismissed.showSettingsDot)

            val newer = release(26113000)
            releases.releases = listOf(stable, newer)
            manager.checkNow().join()

            val shown = manager.awaitState { it.available == newer }
            assertTrue(shown.showBanner)
            assertFalse(shown.showSettingsDot)
        }

    @Test
    fun `switching to nightly checks at once and offers the prerelease`() =
        runTest {
            releases.releases = listOf(nightly)
            val manager = manager()
            manager.checkNow().join()
            manager.awaitState { it.check == CheckStatus.UpToDate }

            manager.setChannel(UpdateChannel.NIGHTLY).join()

            val state = manager.awaitState { it.available != null }
            assertEquals(UpdateChannel.NIGHTLY, state.channel)
            assertEquals(nightly, state.available)
            assertEquals(listOf(UpdateChannel.STABLE, UpdateChannel.NIGHTLY), releases.requestedChannels)
        }

    @Test
    fun `switching back to stable drops the nightly release that the last check found`() =
        runTest {
            releases.releases = listOf(nightly)
            val manager = manager()
            manager.setChannel(UpdateChannel.NIGHTLY).join()
            manager.awaitState { it.available != null }

            releases.failure = IOException("no network")
            manager.setChannel(UpdateChannel.STABLE).join()

            val state = manager.awaitState { it.channel == UpdateChannel.STABLE && it.check is CheckStatus.Failed }
            assertNull(state.available)
        }

    @Test
    fun `a nightly build on stable waits for a stable release with a higher versionCode`() =
        runTest {
            releases.releases = listOf(stable)
            val manager = manager(installed = InstalledVersion(nightly.versionCode, nightly.versionName))

            manager.checkNow().join()

            val waiting = manager.awaitState { it.check == CheckStatus.UpToDate }
            assertTrue(waiting.waitingForStable)
            assertNull(waiting.available)

            val nextStable = release(26113000)
            releases.releases = listOf(stable, nextStable)
            manager.checkNow().join()

            val offered = manager.awaitState { it.available != null }
            assertEquals(nextStable, offered.available)
            assertFalse(offered.waitingForStable)
        }

    @Test
    fun `the last result survives a restart and disappears once that release is installed`() =
        runTest {
            releases.releases = listOf(stable)
            manager().checkNow().join()

            val restarted = manager()
            assertEquals(stable, restarted.awaitState { it.available != null }.available)

            val updated = manager(installed = InstalledVersion(stable.versionCode, stable.versionName))
            val state = updated.awaitState { it.dismissedVersionCode == 0L }
            assertNull(state.available)
            assertTrue(releases.requestedChannels.size == 1)
        }

    @Test
    fun `an update asks for the install permission before it downloads`() =
        runTest {
            releases.releases = listOf(stable)
            http.serve(stable, apkBytes)
            installer.canInstall = false
            val manager = manager()
            manager.checkNow().join()
            manager.awaitState { it.available != null }

            manager.startUpdate()

            assertTrue(manager.awaitState { it.askInstallPermission }.askInstallPermission)
            assertTrue(stable.apkUrl !in http.requests)

            installer.canInstall = true
            manager.onInstallPermissionResult()

            val state = manager.awaitState { it.download == DownloadStatus.Installing }
            assertFalse(state.askInstallPermission)
            assertEquals(1, installer.installed.size)
        }

    @Test
    fun `a denied install permission closes the prompt and downloads nothing`() =
        runTest {
            releases.releases = listOf(stable)
            installer.canInstall = false
            val manager = manager()
            manager.checkNow().join()
            manager.awaitState { it.available != null }
            manager.startUpdate()
            manager.awaitState { it.askInstallPermission }

            manager.onInstallPermissionResult()

            val state = manager.awaitState { !it.askInstallPermission }
            assertEquals(DownloadStatus.Idle, state.download)
            assertTrue(http.requests.none { it == stable.apkUrl })
        }

    @Test
    fun `a verified APK goes to the installer`() =
        runTest {
            releases.releases = listOf(stable)
            http.serve(stable, apkBytes)
            val manager = manager()
            manager.checkNow().join()
            manager.awaitState { it.available != null }

            manager.startUpdate()

            manager.awaitState { it.download == DownloadStatus.Installing }
            assertEquals(
                apkBytes.toList(),
                installer.installed
                    .single()
                    .readBytes()
                    .toList(),
            )
        }

    @Test
    fun `a checksum mismatch discards the APK and retry downloads again`() =
        runTest {
            releases.releases = listOf(stable)
            http.serve(stable, apkBytes, publishedHashOf = "tampered".toByteArray())
            val manager = manager()
            manager.checkNow().join()
            manager.awaitState { it.available != null }

            manager.startUpdate()

            val failed = manager.awaitState { it.download is DownloadStatus.Failed }
            assertEquals(DownloadStatus.Failed(UpdateManager.CHECKSUM_MISMATCH), failed.download)
            assertTrue(failed.showBanner)
            assertTrue(installer.installed.isEmpty())
            assertTrue(File(dir, "updates").listFiles().orEmpty().isEmpty())

            http.serve(stable, apkBytes)
            manager.startUpdate()

            manager.awaitState { it.download == DownloadStatus.Installing }
            assertEquals(1, installer.installed.size)
        }

    @Test
    fun `closing a download error hides it`() =
        runTest {
            releases.releases = listOf(stable)
            val manager = manager()
            manager.checkNow().join()
            manager.awaitState { it.available != null }
            manager.startUpdate()
            assertEquals(
                DownloadStatus.Failed(UpdateManager.DOWNLOAD_FAILED),
                manager.awaitState { it.download is DownloadStatus.Failed }.download,
            )

            manager.clearDownloadError()

            assertEquals(DownloadStatus.Idle, manager.awaitState { it.download == DownloadStatus.Idle }.download)
        }

    @Test
    fun `install results move the download state`() =
        runTest {
            val manager = manager()
            val confirmation = mockk<Intent>()

            manager.onInstallResult(InstallResult.NeedsConfirmation(confirmation))
            assertSame(confirmation, manager.confirmations.first())

            manager.onInstallResult(InstallResult.Failed("INSTALL_FAILED_UPDATE_INCOMPATIBLE"))
            assertEquals(
                DownloadStatus.Failed(UpdateManager.INSTALL_FAILED),
                manager.awaitState { it.download is DownloadStatus.Failed }.download,
            )

            manager.onInstallResult(InstallResult.Cancelled)
            assertEquals(DownloadStatus.Idle, manager.awaitState { it.download == DownloadStatus.Idle }.download)
        }
}
