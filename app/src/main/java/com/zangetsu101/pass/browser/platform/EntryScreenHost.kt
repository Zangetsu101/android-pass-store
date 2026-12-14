// SPDX-License-Identifier: GPL-3.0-or-later
package com.zangetsu101.pass.browser.platform

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.fragment.app.FragmentActivity
import com.zangetsu101.pass.decryption.Decryption
import com.zangetsu101.pass.passstore.EntryWriter
import com.zangetsu101.pass.ui.theme.PassTheme

/** The root of an activity that shows entries. It decrypts with [activity] and shows a snackbar for each failed push. */
@Composable
internal fun EntryScreenHost(
    activity: FragmentActivity,
    decryption: Decryption,
    entryWriter: EntryWriter,
    content: @Composable BoxScope.() -> Unit,
) {
    val unlocker = remember(activity, decryption) { EntryUnlocker { entry -> decryption.decryptForEntryDetail(entry, activity) } }
    CompositionLocalProvider(LocalEntryUnlocker provides unlocker) {
        PassTheme {
            val snackbar = remember { SnackbarHostState() }
            LaunchedEffect(entryWriter) {
                entryWriter.pushFailures.collect { snackbar.showSnackbar("saved locally · push failed") }
            }
            Box(Modifier.fillMaxSize()) {
                content()
                SnackbarHost(
                    hostState = snackbar,
                    modifier = Modifier.align(Alignment.BottomCenter).windowInsetsPadding(WindowInsets.safeDrawing),
                )
            }
        }
    }
}
