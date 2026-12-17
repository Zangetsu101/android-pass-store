// SPDX-License-Identifier: GPL-3.0-or-later
package com.zangetsu101.pass.keymanagement.session

import android.os.SystemClock
import java.time.Clock
import javax.inject.Inject

/** The wall-clock time of the last boot of the device. */
fun interface BootTime {
    fun millis(): Long
}

class AndroidBootTime
    @Inject
    constructor(
        private val clock: Clock,
    ) : BootTime {
        override fun millis() = clock.millis() - SystemClock.elapsedRealtime()
    }
