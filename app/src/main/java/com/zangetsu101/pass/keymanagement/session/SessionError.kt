// SPDX-License-Identifier: GPL-3.0-or-later
package com.zangetsu101.pass.keymanagement.session

sealed class SessionError(
    message: String,
    cause: Throwable? = null,
) : Exception(message, cause) {
    class WrongPassphrase : SessionError("wrong passphrase")

    class NoActiveSession : SessionError("no active session")

    class PassphraseTooLong : SessionError("passphrase is too long")
}
