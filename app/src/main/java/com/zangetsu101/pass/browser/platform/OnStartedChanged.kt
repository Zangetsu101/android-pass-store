// SPDX-License-Identifier: GPL-3.0-or-later
package com.zangetsu101.pass.browser.platform

import androidx.activity.compose.LocalActivity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.compose.LocalLifecycleOwner

@Composable
internal fun OnStartedChanged(
    key: Any,
    onChange: (started: Boolean) -> Unit,
) {
    // Observe the Activity lifecycle rather than Navigation 3's per-entry LocalLifecycleOwner,
    // which drops to CREATED immediately on pop before the exit animation finishes.
    val lifecycleOwner = (LocalActivity.current as? LifecycleOwner) ?: LocalLifecycleOwner.current
    val currentOnChange by rememberUpdatedState(onChange)
    DisposableEffect(key, lifecycleOwner) {
        val observer =
            LifecycleEventObserver { _, event ->
                when (event) {
                    Lifecycle.Event.ON_START -> currentOnChange(true)
                    Lifecycle.Event.ON_STOP -> currentOnChange(false)
                    else -> Unit
                }
            }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
}
