// SPDX-License-Identifier: GPL-3.0-or-later
package com.zangetsu101.pass.browser.platform

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner

@Composable
internal fun OnResumedChanged(
    key: Any,
    onChange: (resumed: Boolean) -> Unit,
) {
    val lifecycleOwner = LocalLifecycleOwner.current
    val currentOnChange by rememberUpdatedState(onChange)
    DisposableEffect(key, lifecycleOwner) {
        val observer =
            LifecycleEventObserver { _, event ->
                when (event) {
                    Lifecycle.Event.ON_RESUME -> currentOnChange(true)
                    Lifecycle.Event.ON_PAUSE -> currentOnChange(false)
                    else -> Unit
                }
            }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
}
