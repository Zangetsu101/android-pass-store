// SPDX-License-Identifier: GPL-3.0-or-later
package com.zangetsu101.pass.browser

import android.os.SystemClock
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * The minute for which a screen shows a decrypted entry. [onExpire] locks the screen when the minute is over.
 * The deadline uses the time since boot, so it also passes while the app is in the background.
 */
internal class AutoLock(
    private val scope: CoroutineScope,
    private val onExpire: () -> Unit,
) {
    private var deadline: Long? = null
    private var job: Job? = null

    /** True while the minute runs. It is a read-only check for collected state, so it never moves the deadline. */
    val isUnexpired: Boolean get() = deadline?.let { SystemClock.elapsedRealtime() < it } == true

    fun start() {
        job?.cancel()
        deadline = SystemClock.elapsedRealtime() + LOCK_AFTER_MILLIS
        job =
            scope.launch {
                delay(LOCK_AFTER_MILLIS)
                refresh()
            }
    }

    fun stop() {
        job?.cancel()
        deadline = null
    }

    /** Calls [onExpire] when the minute is over, for example after the app was in the background. */
    fun refresh() {
        val end = deadline ?: return
        if (SystemClock.elapsedRealtime() >= end) onExpire()
    }
}

private const val LOCK_AFTER_MILLIS = 60_000L
