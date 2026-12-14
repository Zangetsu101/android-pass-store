// SPDX-License-Identifier: GPL-3.0-or-later
package com.zangetsu101.pass.browser.platform

import android.os.SystemClock
import javax.inject.Inject

internal interface BrowserClock {
    /** The time since boot. It includes deep sleep, so the auto-lock deadline stays correct after the device sleeps. */
    fun elapsedRealtimeMillis(): Long

    fun epochSeconds(): Long
}

internal class AndroidBrowserClock
    @Inject
    constructor() : BrowserClock {
        override fun elapsedRealtimeMillis(): Long = SystemClock.elapsedRealtime()

        override fun epochSeconds(): Long = System.currentTimeMillis() / 1000
    }
