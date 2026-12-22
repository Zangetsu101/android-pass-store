// SPDX-License-Identifier: GPL-3.0-or-later
package com.zangetsu101.pass.ui

import android.content.Context
import android.content.Intent

fun Context.shareSshKey(publicKey: String) {
    val send =
        Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, publicKey)
        }
    startActivity(Intent.createChooser(send, "share ssh key"))
}
