// SPDX-License-Identifier: GPL-3.0-or-later
package com.zangetsu101.pass.browser.platform

internal data class SecretCopy(
    val label: String,
    val value: String,
    val timeoutMillis: Long,
)

internal class FakeSecretClipboard : SecretClipboard {
    val copies = mutableListOf<SecretCopy>()

    override fun copy(
        label: String,
        value: String,
        timeoutMillis: Long,
    ) {
        copies += SecretCopy(label, value, timeoutMillis)
    }
}

internal class FakeBrowserClock(
    var elapsed: () -> Long = { 0L },
    var epochSeconds: Long = 0L,
) : BrowserClock {
    override fun elapsedRealtimeMillis(): Long = elapsed()

    override fun epochSeconds(): Long = epochSeconds
}
