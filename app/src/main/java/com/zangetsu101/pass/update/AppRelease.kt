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

/** The release notes of one version included in an update. */
@Serializable
data class VersionNotes(
    val versionName: String,
    val notes: String,
)

/** The release to install and the notes of up to [MAX_RELEASE_NOTES] newer versions, newest first. */
@Serializable
data class AvailableUpdate(
    val release: AppRelease,
    val notes: List<VersionNotes>,
)

/** Hard cap on how many versions' release notes are combined when upgrading across multiple releases. */
const val MAX_RELEASE_NOTES = 5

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
 * Returns the update to offer, or null when no release on [channel] has a higher
 * versionCode than [installedVersionCode]. Android refuses to install a lower
 * versionCode in place, so a nightly build on the stable channel waits for the next
 * stable release.
 */
fun selectUpdate(
    releases: List<AppRelease>,
    channel: UpdateChannel,
    installedVersionCode: Long,
): AvailableUpdate? {
    val newer =
        releases
            .filter { channel.accepts(it) && it.versionCode > installedVersionCode }
            .sortedByDescending { it.versionCode }
    val target = newer.firstOrNull() ?: return null
    val notes =
        newer
            .take(MAX_RELEASE_NOTES)
            .map { VersionNotes(it.versionName, stripWhatsChangedHeading(it.notes)) }
    return AvailableUpdate(release = target, notes = notes)
}

private val WHATS_CHANGED_HEADING = Regex("""^##\s+what['’]s changed\s*(\n|$)""", RegexOption.IGNORE_CASE)

internal fun stripWhatsChangedHeading(notes: String): String = notes.trim().replaceFirst(WHATS_CHANGED_HEADING, "").trim()

/** True when the automatic check on app open should hit the network. */
fun isCheckDue(
    channel: UpdateChannel,
    lastCheckEpochMs: Long,
    nowEpochMs: Long,
): Boolean {
    if (lastCheckEpochMs <= 0L || nowEpochMs < lastCheckEpochMs) return true
    return nowEpochMs - lastCheckEpochMs >= channel.checkInterval.inWholeMilliseconds
}
