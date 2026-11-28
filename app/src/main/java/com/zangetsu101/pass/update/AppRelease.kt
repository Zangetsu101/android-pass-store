// SPDX-License-Identifier: GPL-3.0-or-later
package com.zangetsu101.pass.update

import kotlinx.serialization.Serializable

/** A GitHub release that carries a signed APK, its SHA-256 file and a versionCode. */
@Serializable
data class AppRelease(
    val versionCode: Long,
    val versionName: String,
    val tag: String,
    val prerelease: Boolean,
    val notes: String,
    val apkUrl: String,
    val apkSizeBytes: Long,
    val sha256Url: String,
)

/** The build that runs on this device. */
data class InstalledVersion(
    val versionCode: Long,
    val versionName: String,
) {
    /** CI names nightly builds `<base>-nightly.<versionCode>`. */
    val isNightly: Boolean get() = NIGHTLY_MARKER in versionName

    private companion object {
        const val NIGHTLY_MARKER = "-nightly"
    }
}

/**
 * Returns the release to offer, or null when no release on [channel] has a higher
 * versionCode than [installedVersionCode]. Android refuses to install a lower
 * versionCode in place, so a nightly build on the stable channel waits for the next
 * stable release.
 */
fun selectUpdate(
    releases: List<AppRelease>,
    channel: UpdateChannel,
    installedVersionCode: Long,
): AppRelease? =
    releases
        .filter { channel.accepts(it) && it.versionCode > installedVersionCode }
        .maxByOrNull { it.versionCode }

/** True when the automatic check on app open should hit the network. */
fun isCheckDue(
    channel: UpdateChannel,
    lastCheckEpochMs: Long,
    nowEpochMs: Long,
): Boolean {
    if (lastCheckEpochMs <= 0L || nowEpochMs < lastCheckEpochMs) return true
    return nowEpochMs - lastCheckEpochMs >= channel.checkInterval.inWholeMilliseconds
}
