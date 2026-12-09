// SPDX-License-Identifier: GPL-3.0-or-later
package com.zangetsu101.pass.browser.platform

import androidx.compose.runtime.staticCompositionLocalOf
import com.zangetsu101.pass.decryption.DecryptedEntry
import com.zangetsu101.pass.passstore.PassEntry

/**
 * Decrypts an entry for entry detail. The user may have to authenticate first.
 * The screen gives an unlocker to each call, so the view model never keeps a reference to the activity.
 */
internal fun interface EntryUnlocker {
    suspend fun unlock(entry: PassEntry): DecryptedEntry
}

internal val LocalEntryUnlocker =
    staticCompositionLocalOf<EntryUnlocker> { error("no EntryUnlocker is provided") }
