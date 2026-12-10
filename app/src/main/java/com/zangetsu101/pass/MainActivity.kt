// SPDX-License-Identifier: GPL-3.0-or-later
package com.zangetsu101.pass

import android.content.ActivityNotFoundException
import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.core.view.WindowCompat
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.zangetsu101.pass.browser.platform.EntryUnlocker
import com.zangetsu101.pass.browser.platform.LocalEntryUnlocker
import com.zangetsu101.pass.decryption.Decryption
import com.zangetsu101.pass.navigation.PassAndroidNavHost
import com.zangetsu101.pass.passstore.EntryWriter
import com.zangetsu101.pass.preferences.AppPreferences
import com.zangetsu101.pass.ui.theme.PassTheme
import com.zangetsu101.pass.update.InstallResult
import com.zangetsu101.pass.update.UpdateManager
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.launch
import javax.inject.Inject

@AndroidEntryPoint
class MainActivity : FragmentActivity() {
    @Inject lateinit var appPreferences: AppPreferences

    @Inject lateinit var decryption: Decryption

    @Inject lateinit var entryWriter: EntryWriter

    @Inject lateinit var updateManager: UpdateManager

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                // Android asks the user to confirm each update with its own screen.
                updateManager.confirmations.collect { intent ->
                    try {
                        startActivity(intent)
                    } catch (e: ActivityNotFoundException) {
                        updateManager.onInstallResult(InstallResult.Failed(e.message))
                    } catch (e: SecurityException) {
                        updateManager.onInstallResult(InstallResult.Failed(e.message))
                    }
                }
            }
        }
        enableEdgeToEdge()
        val systemBars = WindowCompat.getInsetsController(window, window.decorView)
        val defaultDarkStatusBarIcons = systemBars.isAppearanceLightStatusBars
        val unlocker = EntryUnlocker { entry -> decryption.decryptForEntryDetail(entry, this@MainActivity) }
        setContent {
            CompositionLocalProvider(LocalEntryUnlocker provides unlocker) {
                PassTheme {
                    val snackbar = remember { SnackbarHostState() }
                    LaunchedEffect(entryWriter) {
                        entryWriter.pushFailures.collect {
                            snackbar.showSnackbar("saved locally · push failed")
                        }
                    }
                    Box(Modifier.fillMaxSize()) {
                        PassAndroidNavHost(appPreferences) { useLightStatusBarIcons ->
                            systemBars.isAppearanceLightStatusBars = !useLightStatusBarIcons && defaultDarkStatusBarIcons
                        }
                        SnackbarHost(
                            hostState = snackbar,
                            modifier = Modifier.align(Alignment.BottomCenter).windowInsetsPadding(WindowInsets.safeDrawing),
                        )
                    }
                }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        // Debug builds are signed with the debug key and cannot install a release APK.
        // They also run the e2e tests, which must not depend on GitHub.
        // The manual check in settings still works in debug builds.
        if (!BuildConfig.DEBUG) updateManager.checkIfDue()
    }
}
