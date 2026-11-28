// SPDX-License-Identifier: GPL-3.0-or-later
package com.zangetsu101.pass.update

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes

class AppReleaseTest {
    private val stable = release(26112800)
    private val olderStable = release(26110100)
    private val nightly = release(26112814, prerelease = true)

    @Test
    fun `stable offers the highest stable release and ignores prereleases`() {
        val update = selectUpdate(listOf(olderStable, nightly, stable), UpdateChannel.STABLE, installedVersionCode = 4)

        assertEquals(stable, update)
    }

    @Test
    fun `nightly offers the highest versionCode of prereleases and stable releases`() {
        assertEquals(nightly, selectUpdate(listOf(stable, nightly), UpdateChannel.NIGHTLY, installedVersionCode = 4))

        val newerStable = release(26112900)
        assertEquals(newerStable, selectUpdate(listOf(newerStable, nightly), UpdateChannel.NIGHTLY, installedVersionCode = 4))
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
        assertEquals(nextStable, selectUpdate(listOf(stable, nextStable), UpdateChannel.STABLE, installedNightly))
    }

    @Test
    fun `the first check is always due`() {
        assertTrue(isCheckDue(UpdateChannel.STABLE, lastCheckEpochMs = 0, nowEpochMs = 1_000))
    }

    @Test
    fun `stable checks at most once in 24 hours`() {
        val last = 1_000_000L
        assertFalse(isCheckDue(UpdateChannel.STABLE, last, last + 23.hours.inWholeMilliseconds))
        assertTrue(isCheckDue(UpdateChannel.STABLE, last, last + 24.hours.inWholeMilliseconds))
    }

    @Test
    fun `nightly checks at most once in 24 hours`() {
        val last = 1_000_000L
        assertFalse(isCheckDue(UpdateChannel.NIGHTLY, last, last + 23.hours.inWholeMilliseconds + 59.minutes.inWholeMilliseconds))
        assertTrue(isCheckDue(UpdateChannel.NIGHTLY, last, last + 24.hours.inWholeMilliseconds))
    }

    @Test
    fun `a clock that moved back makes the check due`() {
        assertTrue(isCheckDue(UpdateChannel.STABLE, lastCheckEpochMs = 5_000, nowEpochMs = 4_000))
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

    @Test
    fun `failure messages name the cause`() {
        assertEquals("offline", checkFailureMessage(java.io.IOException("no route")))
        assertEquals("rate limited", checkFailureMessage(HttpStatusException(403, "https://api.github.com")))
        assertEquals("rate limited", checkFailureMessage(HttpStatusException(429, "https://api.github.com")))
        assertEquals("check failed", checkFailureMessage(IllegalStateException("bad json")))
    }
}
