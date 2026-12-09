// SPDX-License-Identifier: GPL-3.0-or-later
package com.zangetsu101.pass.browser.platform

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import com.zangetsu101.pass.browser.ClipboardClearReceiver
import com.zangetsu101.pass.util.markSensitive
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject

/** Copies a secret to the clipboard. The clipboard clears the secret after [timeoutMillis]. */
internal fun interface SecretClipboard {
    fun copy(
        label: String,
        value: String,
        timeoutMillis: Long,
    )
}

/** Uses an alarm so the clipboard still clears if the app process is killed. */
internal class AndroidSecretClipboard
    @Inject
    constructor(
        @ApplicationContext private val context: Context,
    ) : SecretClipboard {
        override fun copy(
            label: String,
            value: String,
            timeoutMillis: Long,
        ) {
            val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            clipboard.setPrimaryClip(ClipData.newPlainText(label, value).markSensitive())
            ClipboardClearReceiver.cancel(context)
            ClipboardClearReceiver.schedule(context, timeoutMillis)
        }
    }
