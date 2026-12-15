// SPDX-License-Identifier: GPL-3.0-or-later
package com.zangetsu101.pass.browser.unlock

internal sealed interface Copied {
    data object Secret : Copied

    data class Field(
        val index: Int,
    ) : Copied
}
