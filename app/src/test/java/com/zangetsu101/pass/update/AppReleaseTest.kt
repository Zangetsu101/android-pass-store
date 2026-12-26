// SPDX-License-Identifier: GPL-3.0-or-later
package com.zangetsu101.pass.update

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments.arguments
import org.junit.jupiter.params.provider.MethodSource

class AppReleaseTest {
    private val stable = release(26112800)
    private val olderStable = release(26110100)
    private val nightly = release(26112814, prerelease = true)

    @Test
    fun `stable offers the highest stable release with notes from all newer stable releases and ignores prereleases`() {
        val update = selectUpdate(listOf(olderStable, nightly, stable), UpdateChannel.STABLE, installedVersionCode = 4)

        assertEquals(
            AvailableUpdate(
                release = stable,
                notes =
                    listOf(
                        VersionNotes(stable.versionName, stable.notes),
                        VersionNotes(olderStable.versionName, olderStable.notes),
                    ),
            ),
            update,
        )
    }

    @Test
    fun `nightly offers the highest versionCode and includes notes across prereleases and stable releases`() {
        assertEquals(
            AvailableUpdate(
                release = nightly,
                notes =
                    listOf(
                        VersionNotes(nightly.versionName, nightly.notes),
                        VersionNotes(stable.versionName, stable.notes),
                    ),
            ),
            selectUpdate(listOf(stable, nightly), UpdateChannel.NIGHTLY, installedVersionCode = 4),
        )

        val newerStable = release(26112900)
        assertEquals(
            AvailableUpdate(
                release = newerStable,
                notes =
                    listOf(
                        VersionNotes(newerStable.versionName, newerStable.notes),
                        VersionNotes(nightly.versionName, nightly.notes),
                    ),
            ),
            selectUpdate(listOf(newerStable, nightly), UpdateChannel.NIGHTLY, installedVersionCode = 4),
        )
    }

    @Test
    fun `selectUpdate caps included release notes at five newest versions`() {
        val releases =
            (1L..7L).map { code ->
                release(code, versionName = "0.$code.0").copy(notes = "## What's changed\n\n- change $code")
            }

        val update = selectUpdate(releases, UpdateChannel.STABLE, installedVersionCode = 0)

        assertEquals(releases.last(), update?.release)
        assertEquals(
            listOf(
                VersionNotes("0.7.0", "- change 7"),
                VersionNotes("0.6.0", "- change 6"),
                VersionNotes("0.5.0", "- change 5"),
                VersionNotes("0.4.0", "- change 4"),
                VersionNotes("0.3.0", "- change 3"),
            ),
            update?.notes,
        )
    }

    @Test
    fun `selectUpdate strips leading What's changed heading`() {
        val r1 = release(10, versionName = "0.4.0").copy(notes = "## What's changed\n\n- a")
        val r2 = release(20, versionName = "0.5.0").copy(notes = "## What’s Changed\n- b")
        val r3 = release(30, versionName = "0.6.0").copy(notes = "## What's changed")

        val update = selectUpdate(listOf(r1, r2, r3), UpdateChannel.STABLE, installedVersionCode = 1)

        assertEquals(
            listOf(
                VersionNotes("0.6.0", ""),
                VersionNotes("0.5.0", "- b"),
                VersionNotes("0.4.0", "- a"),
            ),
            update?.notes,
        )
    }

    @Test
    fun `selectUpdate keeps custom and mid-body headings intact`() {
        val r1 = release(10, versionName = "0.4.0").copy(notes = "## Highlights\n\n- a")
        val r2 = release(20, versionName = "0.5.0").copy(notes = "## What's changed in 0.5\n\n- b")
        val r3 = release(30, versionName = "0.6.0").copy(notes = "Summary.\n\n## What's changed\n- c")

        val update = selectUpdate(listOf(r1, r2, r3), UpdateChannel.STABLE, installedVersionCode = 1)

        assertEquals(
            listOf(
                VersionNotes("0.6.0", "Summary.\n\n## What's changed\n- c"),
                VersionNotes("0.5.0", "## What's changed in 0.5\n\n- b"),
                VersionNotes("0.4.0", "## Highlights\n\n- a"),
            ),
            update?.notes,
        )
    }

    @Test
    fun `no release is offered when none has a higher versionCode`() {
        assertNull(selectUpdate(listOf(stable), UpdateChannel.STABLE, installedVersionCode = stable.versionCode))
        assertNull(selectUpdate(emptyList(), UpdateChannel.NIGHTLY, installedVersionCode = 4))
    }

    @Test
    fun `a nightly build on the stable channel waits for a stable release with a higher versionCode`() {
        val installedNightly = nightly.versionCode

        assertNull(selectUpdate(listOf(stable, nightly), UpdateChannel.STABLE, installedNightly))

        val nextStable = release(26113000)
        assertEquals(
            AvailableUpdate(nextStable, listOf(VersionNotes(nextStable.versionName, nextStable.notes))),
            selectUpdate(listOf(stable, nextStable), UpdateChannel.STABLE, installedNightly),
        )
    }

    @ParameterizedTest(name = "{0}: {1} ms after the last check is due = {2}")
    @MethodSource("checkIntervalBoundaries")
    fun `the automatic check is due 24 hours after the last check on each channel`(
        channel: UpdateChannel,
        elapsedMs: Long,
        due: Boolean,
    ) {
        assertEquals(due, isCheckDue(channel, LAST_CHECK, LAST_CHECK + elapsedMs))
    }

    @Test
    fun `the first check is always due`() {
        assertTrue(isCheckDue(UpdateChannel.STABLE, lastCheckEpochMs = 0, nowEpochMs = 1_000))
        assertTrue(isCheckDue(UpdateChannel.NIGHTLY, lastCheckEpochMs = 0, nowEpochMs = 1_000))
    }

    @Test
    fun `a clock that moved back makes the check due`() {
        assertTrue(isCheckDue(UpdateChannel.STABLE, lastCheckEpochMs = 5_000, nowEpochMs = 4_000))
        assertTrue(isCheckDue(UpdateChannel.NIGHTLY, lastCheckEpochMs = 5_000, nowEpochMs = 4_000))
    }

    @Test
    fun `CI names nightly builds with a nightly marker`() {
        assertTrue(InstalledVersion(26112814, "0.3.0-nightly.26112814").isNightly)
        assertFalse(InstalledVersion(26112800, "0.4.0").isNightly)
    }

    @Test
    fun `an unknown channel label means stable`() {
        assertEquals(UpdateChannel.STABLE, UpdateChannel.fromLabel(null))
        assertEquals(UpdateChannel.STABLE, UpdateChannel.fromLabel("beta"))
        assertEquals(UpdateChannel.NIGHTLY, UpdateChannel.fromLabel("nightly"))
    }

    companion object {
        private const val LAST_CHECK = 1_800_000_000_000L

        @JvmStatic
        fun checkIntervalBoundaries() =
            listOf(
                arguments(UpdateChannel.STABLE, 86_399_999L, false),
                arguments(UpdateChannel.STABLE, 86_400_000L, true),
                arguments(UpdateChannel.STABLE, 86_400_001L, true),
                arguments(UpdateChannel.NIGHTLY, 86_399_999L, false),
                arguments(UpdateChannel.NIGHTLY, 86_400_000L, true),
                arguments(UpdateChannel.NIGHTLY, 86_400_001L, true),
            )
    }
}
