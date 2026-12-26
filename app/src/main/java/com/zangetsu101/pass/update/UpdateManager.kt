// SPDX-License-Identifier: GPL-3.0-or-later
package com.zangetsu101.pass.update

import android.content.Intent
import com.zangetsu101.pass.di.AppBackgroundScope
import com.zangetsu101.pass.preferences.AppPreferences
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import java.io.IOException
import java.time.Clock
import javax.inject.Inject
import javax.inject.Singleton

sealed interface CheckStatus {
    data object Idle : CheckStatus

    data object Checking : CheckStatus

    data object UpToDate : CheckStatus

    data class Failed(
        val message: String,
    ) : CheckStatus
}

sealed interface DownloadStatus {
    data object Idle : DownloadStatus

    data class Downloading(
        val percent: Int,
    ) : DownloadStatus

    data object Verifying : DownloadStatus

    /** Android has the APK and shows its own confirmation. */
    data object Installing : DownloadStatus

    data class Failed(
        val message: String,
    ) : DownloadStatus
}

data class UpdateState(
    val installed: InstalledVersion,
    val channel: UpdateChannel = UpdateChannel.STABLE,
    /** The release that can replace the installed build and its release notes, or null. */
    val available: AvailableUpdate? = null,
    val dismissedVersionCode: Long = 0,
    val check: CheckStatus = CheckStatus.Idle,
    val download: DownloadStatus = DownloadStatus.Idle,
    /** True while the app asks for the "install unknown apps" permission. */
    val askInstallPermission: Boolean = false,
) {
    /** The entry browser shows the banner for a new release and for every download state. */
    val showBanner: Boolean
        get() = download != DownloadStatus.Idle || (available != null && available.release.versionCode > dismissedVersionCode)

    /** The user dismissed the banner for [available], so the settings icon shows a dot. */
    val showSettingsDot: Boolean get() = available != null && !showBanner

    /**
     * A nightly build on the stable channel. Android cannot install a lower versionCode in
     * place, so the device waits for the next stable release.
     */
    val waitingForStable: Boolean
        get() = installed.isNightly && channel == UpdateChannel.STABLE && available == null
}

/**
 * Finds, downloads and installs app updates. It runs in the app scope, so a download
 * continues when the user moves between screens.
 */
@Singleton
class UpdateManager
    @Inject
    constructor(
        private val releaseSource: ReleaseSource,
        private val downloader: ApkDownloader,
        private val installer: ApkInstaller,
        private val preferences: AppPreferences,
        private val installed: InstalledVersion,
        private val clock: Clock,
        @AppBackgroundScope private val scope: CoroutineScope,
    ) {
        private val json = Json { ignoreUnknownKeys = true }
        private val session = MutableStateFlow(Session())
        private val confirmationChannel = Channel<Intent>(Channel.BUFFERED)
        private var checkJob: Job? = null
        private var downloadJob: Job? = null

        val state: StateFlow<UpdateState> =
            combine(
                preferences.updateChannel,
                preferences.knownUpdateJson,
                preferences.dismissedUpdateVersionCode,
                session,
            ) { label, knownJson, dismissed, session ->
                val channel = UpdateChannel.fromLabel(label)
                UpdateState(
                    installed = installed,
                    channel = channel,
                    available = decode(knownJson)?.takeIf { channel.accepts(it.release) && it.release.versionCode > installed.versionCode },
                    dismissedVersionCode = dismissed,
                    check = session.check,
                    download = session.download,
                    askInstallPermission = session.askInstallPermission,
                )
            }.stateIn(scope, SharingStarted.Eagerly, UpdateState(installed))

        /** Android's "update this app?" screens. MainActivity starts each one. */
        val confirmations: Flow<Intent> = confirmationChannel.receiveAsFlow()

        /** The automatic check on app open. It obeys the throttle of the channel and fails silently. */
        fun checkIfDue(): Job {
            checkJob?.takeIf { it.isActive }?.let { return it }
            return scope
                .launch {
                    val channel = UpdateChannel.fromLabel(preferences.updateChannel.first())
                    val lastCheck = preferences.lastUpdateCheckEpochMs.first()
                    if (isCheckDue(channel, lastCheck, clock.millis())) check(channel, manual = false)
                }.also { checkJob = it }
        }

        /** The check in settings. It ignores the throttle and shows errors. */
        fun checkNow(): Job {
            checkJob?.cancel()
            return scope
                .launch { check(UpdateChannel.fromLabel(preferences.updateChannel.first()), manual = true) }
                .also { checkJob = it }
        }

        /** Saves [channel] and checks it at once. */
        fun setChannel(channel: UpdateChannel): Job {
            checkJob?.cancel()
            clearDownloadError()
            return scope
                .launch {
                    withContext(NonCancellable) { preferences.setUpdateChannel(channel.label) }
                    check(channel, manual = true)
                }.also { checkJob = it }
        }

        /** Hides the banner for the current release. A higher versionCode shows it again. */
        fun dismissBanner() {
            val versionCode =
                state.value.available
                    ?.release
                    ?.versionCode ?: return
            scope.launch { preferences.setDismissedUpdateVersionCode(versionCode) }
        }

        fun startUpdate() {
            val release = state.value.available?.release ?: return
            if (downloadJob?.isActive == true) return
            if (!installer.canRequestInstalls()) {
                session.update { it.copy(askInstallPermission = true) }
                return
            }
            session.update { it.copy(askInstallPermission = false, download = DownloadStatus.Downloading(0)) }
            downloadJob = scope.launch { downloadAndInstall(release) }
        }

        /** The user came back from the system screen for the "install unknown apps" permission. */
        fun onInstallPermissionResult() {
            session.update { it.copy(askInstallPermission = false) }
            if (installer.canRequestInstalls()) startUpdate()
        }

        fun dismissInstallPermission() {
            session.update { it.copy(askInstallPermission = false) }
        }

        fun cancelDownload() {
            downloadJob?.cancel()
            session.update { it.copy(download = DownloadStatus.Idle) }
        }

        fun clearDownloadError() {
            session.update { if (it.download is DownloadStatus.Failed) it.copy(download = DownloadStatus.Idle) else it }
        }

        fun onInstallResult(result: InstallResult) {
            when (result) {
                is InstallResult.NeedsConfirmation -> confirmationChannel.trySend(result.confirmation)
                InstallResult.Installed, InstallResult.Cancelled -> session.update { it.copy(download = DownloadStatus.Idle) }
                is InstallResult.Failed -> session.update { it.copy(download = DownloadStatus.Failed(INSTALL_FAILED)) }
            }
        }

        private suspend fun check(
            channel: UpdateChannel,
            manual: Boolean,
        ) {
            session.update { it.copy(check = CheckStatus.Checking) }
            val update =
                try {
                    selectUpdate(releaseSource.releases(channel), channel, installed.versionCode)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: Exception) {
                    val status = if (manual) CheckStatus.Failed(checkFailureMessage(failure)) else CheckStatus.Idle
                    session.update { it.copy(check = status) }
                    return
                }
            preferences.setUpdateCheckResult(clock.millis(), update?.let { json.encodeToString(AvailableUpdate.serializer(), it) })
            session.update { it.copy(check = if (update == null) CheckStatus.UpToDate else CheckStatus.Idle) }
        }

        private suspend fun downloadAndInstall(release: AppRelease) {
            val apk =
                try {
                    downloader.download(
                        release,
                        onProgress = { fraction -> showProgress((fraction * 100).toInt()) },
                        onVerifying = { session.update { it.copy(download = DownloadStatus.Verifying) } },
                    )
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: ChecksumMismatchException) {
                    return fail(CHECKSUM_MISMATCH)
                } catch (_: Exception) {
                    return fail(DOWNLOAD_FAILED)
                }
            session.update { it.copy(download = DownloadStatus.Installing) }
            try {
                installer.install(apk)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                fail(INSTALL_FAILED)
            }
        }

        private fun showProgress(percent: Int) {
            session.update {
                val current = it.download
                // Progress arrives for each buffer. Publish only a new whole percent.
                if (current is DownloadStatus.Downloading && current.percent != percent) {
                    it.copy(download = DownloadStatus.Downloading(percent))
                } else {
                    it
                }
            }
        }

        private fun fail(message: String) {
            session.update { it.copy(download = DownloadStatus.Failed(message)) }
        }

        private fun decode(releaseJson: String?): AvailableUpdate? {
            if (releaseJson == null) return null
            return decodeAs(AvailableUpdate.serializer(), releaseJson)
                ?: decodeAs(AppRelease.serializer(), releaseJson)?.let { release ->
                    AvailableUpdate(
                        release = release,
                        notes = listOf(VersionNotes(release.versionName, stripWhatsChangedHeading(release.notes))),
                    )
                }
        }

        private fun <T> decodeAs(
            serializer: KSerializer<T>,
            raw: String,
        ): T? =
            try {
                json.decodeFromString(serializer, raw)
            } catch (_: SerializationException) {
                null
            } catch (_: IllegalArgumentException) {
                null
            }

        private data class Session(
            val check: CheckStatus = CheckStatus.Idle,
            val download: DownloadStatus = DownloadStatus.Idle,
            val askInstallPermission: Boolean = false,
        )

        companion object {
            const val CHECKSUM_MISMATCH = "sha-256 mismatch · apk discarded"
            const val DOWNLOAD_FAILED = "download failed · apk discarded"
            const val INSTALL_FAILED = "install failed"
        }
    }

internal fun checkFailureMessage(failure: Exception): String =
    when {
        failure is HttpStatusException && (failure.status == 403 || failure.status == 429) -> "rate limited"
        failure is IOException -> "offline"
        else -> "check failed"
    }
