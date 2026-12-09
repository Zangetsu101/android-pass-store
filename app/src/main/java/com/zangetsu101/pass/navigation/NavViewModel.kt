// SPDX-License-Identifier: GPL-3.0-or-later
package com.zangetsu101.pass.navigation

import androidx.lifecycle.ViewModel
import com.zangetsu101.pass.keymanagement.session.SessionOperations
import com.zangetsu101.pass.keymanagement.session.SessionState
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject

@HiltViewModel
class NavViewModel
    @Inject
    constructor(
        private val sessionOperations: SessionOperations,
    ) : ViewModel() {
        fun requiresSessionStart(): Boolean = sessionOperations.sessionState.value !is SessionState.Active
    }
