// SPDX-License-Identifier: GPL-3.0-or-later
package com.zangetsu101.pass.update

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import androidx.core.content.IntentCompat
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject

sealed interface InstallResult {
    /** Android needs the user to confirm the update. MainActivity starts [confirmation]. */
    data class NeedsConfirmation(
        val confirmation: Intent,
    ) : InstallResult

    data object Installed : InstallResult

    data object Cancelled : InstallResult

    data class Failed(
        val message: String?,
    ) : InstallResult
}

/** Receives install session status from [PackageInstallerApkInstaller]. */
@AndroidEntryPoint
class InstallResultReceiver : BroadcastReceiver() {
    @Inject lateinit var updateManager: UpdateManager

    override fun onReceive(
        context: Context,
        intent: Intent,
    ) {
        val message = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)
        val result =
            when (intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
                PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                    IntentCompat
                        .getParcelableExtra(intent, Intent.EXTRA_INTENT, Intent::class.java)
                        ?.let { InstallResult.NeedsConfirmation(it) }
                        ?: InstallResult.Failed(message)
                }

                PackageInstaller.STATUS_SUCCESS -> {
                    InstallResult.Installed
                }

                PackageInstaller.STATUS_FAILURE_ABORTED -> {
                    InstallResult.Cancelled
                }

                else -> {
                    InstallResult.Failed(message)
                }
            }
        updateManager.onInstallResult(result)
    }
}
