// SPDX-License-Identifier: GPL-3.0-or-later
package com.zangetsu101.pass.keymanagement.session

import android.os.SystemClock
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class AndroidBootTimeTest {
    @Test
    fun `the boot time is the wall-clock time minus the time since boot`() {
        SystemClock.setCurrentTimeMillis(600_000L)
        val clock = Clock.fixed(Instant.ofEpochMilli(1_700_000_000_000L), ZoneOffset.UTC)

        assertEquals(1_699_999_400_000L, AndroidBootTime(clock).millis())
    }
}
