// SPDX-License-Identifier: GPL-3.0-or-later
package com.zangetsu101.pass.keymanagement

interface KeyManagement {
    /** Ends the session and deletes every key. It tries each step, even after a failure. Then it throws the first failure. */
    fun clearAllKeys()
}
