// SPDX-License-Identifier: GPL-3.0-or-later
package com.zangetsu101.pass.testing

import androidx.fragment.app.FragmentActivity
import com.zangetsu101.pass.keymanagement.session.EndReason
import com.zangetsu101.pass.keymanagement.session.SessionOperations
import com.zangetsu101.pass.keymanagement.session.SessionState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** A session with no key, timer or prompt. A test ends it with [endSession], as the timer or the user does. */
internal class FakeSessionOperations(
    initial: SessionState = SessionState.Active,
) : SessionOperations {
    private val state = MutableStateFlow(initial)
    override val sessionState: StateFlow<SessionState> = state.asStateFlow()

    override suspend fun createSession(passphrase: String) {
        state.value = SessionState.Active
    }

    override fun endSession(reason: EndReason) {
        state.value = SessionState.Inactive(reason)
    }

    override fun touchSession() = Unit

    override suspend fun getPassphrase(activity: FragmentActivity): String =
        throw UnsupportedOperationException("the fake session has no passphrase")
}
