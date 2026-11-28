// SPDX-License-Identifier: GPL-3.0-or-later
package com.zangetsu101.pass.update

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.IntentSender
import android.content.pm.PackageInstaller
import android.os.Build
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext
import java.io.File
import javax.inject.Inject
import javax.inject.Named

/** Hands a verified APK to Android. */
interface ApkInstaller {
    /** The "install unknown apps" permission for this app. */
    fun canRequestInstalls(): Boolean

    /** Commits [apk] to an install session. [InstallResultReceiver] reports the outcome. */
    suspend fun install(apk: File)
}

class PackageInstallerApkInstaller
    @Inject
    constructor(
        @ApplicationContext private val context: Context,
        @Named("IoDispatcher") private val io: CoroutineDispatcher,
    ) : ApkInstaller {
        override fun canRequestInstalls(): Boolean = context.packageManager.canRequestPackageInstalls()

        override suspend fun install(apk: File) =
            withContext(io) {
                val installer = context.packageManager.packageInstaller
                val params =
                    PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
                        setAppPackageName(context.packageName)
                        setSize(apk.length())
                        // Always show Android's "update this app?" confirmation.
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                            setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_REQUIRED)
                        }
                    }
                val sessionId = installer.createSession(params)
                var committed = false
                try {
                    installer.openSession(sessionId).use { session ->
                        session.openWrite("base.apk", 0, apk.length()).use { output ->
                            apk.inputStream().use { it.copyTo(output) }
                            session.fsync(output)
                        }
                        session.commit(statusReceiver(sessionId))
                        committed = true
                    }
                } finally {
                    if (!committed) installer.abandonSession(sessionId)
                    // The session holds its own copy of the APK.
                    apk.delete()
                }
            }

        private fun statusReceiver(sessionId: Int): IntentSender {
            val intent = Intent(context, InstallResultReceiver::class.java).setPackage(context.packageName)
            // The installer adds the status extras, so the PendingIntent must be mutable.
            val mutable = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0
            return PendingIntent
                .getBroadcast(context, sessionId, intent, PendingIntent.FLAG_UPDATE_CURRENT or mutable)
                .intentSender
        }
    }
