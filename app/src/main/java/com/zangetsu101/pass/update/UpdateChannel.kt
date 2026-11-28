// SPDX-License-Identifier: GPL-3.0-or-later
package com.zangetsu101.pass.update

import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours

/** Which GitHub releases the app offers as updates. */
enum class UpdateChannel(
    val label: String,
    val checkInterval: Duration,
) {
    /** Tagged `v*` releases that are not prereleases. */
    STABLE("stable", 24.hours),

    /** Nightly prereleases and stable releases, whichever has the higher versionCode. */
    NIGHTLY("nightly", 24.hours),
    ;

    fun accepts(release: AppRelease): Boolean = this == NIGHTLY || !release.prerelease

    companion object {
        fun fromLabel(label: String?): UpdateChannel = entries.firstOrNull { it.label == label } ?: STABLE
    }
}
