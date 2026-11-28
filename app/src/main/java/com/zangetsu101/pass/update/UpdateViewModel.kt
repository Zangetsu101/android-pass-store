// SPDX-License-Identifier: GPL-3.0-or-later
package com.zangetsu101.pass.update

import androidx.lifecycle.ViewModel
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.StateFlow
import javax.inject.Inject

/** Gives the entry browser and settings access to the [UpdateManager] that the app shares. */
@HiltViewModel
class UpdateViewModel
    @Inject
    constructor(
        private val manager: UpdateManager,
    ) : ViewModel() {
        val state: StateFlow<UpdateState> = manager.state

        fun checkNow() {
            manager.checkNow()
        }

        fun setChannel(channel: UpdateChannel) {
            manager.setChannel(channel)
        }

        fun dismissBanner() = manager.dismissBanner()

        fun startUpdate() = manager.startUpdate()

        fun onInstallPermissionResult() = manager.onInstallPermissionResult()

        fun dismissInstallPermission() = manager.dismissInstallPermission()

        fun cancelDownload() = manager.cancelDownload()

        fun clearDownloadError() = manager.clearDownloadError()
    }
