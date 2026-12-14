// SPDX-License-Identifier: GPL-3.0-or-later
package com.zangetsu101.pass.browser.detail

import com.zangetsu101.pass.browser.platform.BrowserClock
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * The minute for which a screen shows a decrypted entry. [onExpire] locks the screen when the minute is over.
 * The deadline uses the time since boot, so the entry locks when the user returns after the device sleeps.
 */
internal class AutoLock(
    private val scope: CoroutineScope,
    private val clock: BrowserClock,
    private val onExpire: () -> Unit,
) {
    private var deadline: Long? = null
    private var job: Job? = null

    /** True when the minute is over and [stop] did not run after it. */
    val isExpired: Boolean get() = deadline?.let { clock.elapsedRealtimeMillis() >= it } == true

    fun start() {
        job?.cancel()
        deadline = clock.elapsedRealtimeMillis() + LOCK_AFTER_MILLIS
        job =
            scope.launch {
                delay(LOCK_AFTER_MILLIS)
                if (isExpired) onExpire()
            }
    }

    fun stop() {
        job?.cancel()
        deadline = null
    }
}

private const val LOCK_AFTER_MILLIS = 60_000L
