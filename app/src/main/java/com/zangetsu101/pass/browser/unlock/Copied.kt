// SPDX-License-Identifier: GPL-3.0-or-later
package com.zangetsu101.pass.browser.unlock

/** The secret or Note Field that the user copied last from an Unlocked Entry. */
internal sealed interface Copied {
    data object Secret : Copied

    data class Field(
        val index: Int,
    ) : Copied
}
