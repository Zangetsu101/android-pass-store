// SPDX-License-Identifier: GPL-3.0-or-later
package com.zangetsu101.pass.addotp

import android.app.Activity
import androidx.activity.compose.LocalActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.SavedStateHandle
import com.zangetsu101.pass.browser.platform.EntryUnlocker
import com.zangetsu101.pass.browser.platform.FakeBrowserClock
import com.zangetsu101.pass.browser.platform.FakeSecretClipboard
import com.zangetsu101.pass.browser.platform.LocalEntryUnlocker
import com.zangetsu101.pass.passstore.InsertPathChecker
import com.zangetsu101.pass.preferences.AppPreferences
import com.zangetsu101.pass.testing.FakeSessionOperations
import com.zangetsu101.pass.testing.TestPassStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class AddOtpFormTest {
    @get:Rule val tempDir = TemporaryFolder()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
    private val store by lazy { TestPassStore(File(tempDir.root, "store"), scope, Dispatchers.Unconfined) }
    private val activity =
        object : Activity(), LifecycleOwner {
            val registry = LifecycleRegistry.createUnsafe(this).apply { currentState = Lifecycle.State.RESUMED }
            override val lifecycle: Lifecycle get() = registry
        }

    @After
    fun tearDown() {
        scope.cancel()
    }

    @Test
    fun `the replace dialog names the old OTP Line and hides only while the screen is stopped`() =
        runComposeUiTest {
            val vm = showDecryptedForm(oldOtpLine = "otpauth://totp/GitHub:alice-old?secret=MY")

            runOnIdle { vm.save() }
            onNodeWithText("replace the otp of dev/github.com/alice?").assertIsDisplayed()
            onNodeWithText("was GitHub · alice-old · git history keeps the old otp line").assertIsDisplayed()

            runOnIdle { activity.registry.currentState = Lifecycle.State.STARTED }
            onNodeWithText("replace the otp of dev/github.com/alice?").assertIsDisplayed()

            runOnIdle { activity.registry.currentState = Lifecycle.State.CREATED }
            onNodeWithText("replace the otp of dev/github.com/alice?").assertDoesNotExist()

            runOnIdle { activity.registry.currentState = Lifecycle.State.STARTED }
            onNodeWithText("replace the otp of dev/github.com/alice?").assertIsDisplayed()
        }

    @Test
    fun `the replace dialog for an old OTP Line with no label shows only the history note`() =
        runComposeUiTest {
            val vm = showDecryptedForm(oldOtpLine = "otpauth://totp?secret=MY")

            runOnIdle { vm.save() }

            onNodeWithText("git history keeps the old otp line").assertIsDisplayed()
        }

    @Test
    fun `the replace button of the dialog replaces the OTP Line`() =
        runComposeUiTest {
            val vm = showDecryptedForm(oldOtpLine = "otpauth://totp/GitHub:alice-old?secret=MY")
            runOnIdle { vm.save() }

            onNodeWithText("replace").performClick()

            waitUntil { vm.state.value is AddOtpUiState.Saved }
            assertEquals("pw\n$LINK\n", store.read(GITHUB))
        }

    @Test
    fun `the cancel button of the dialog closes it and keeps the old OTP Line`() =
        runComposeUiTest {
            val vm = showDecryptedForm(oldOtpLine = "otpauth://totp/GitHub:alice-old?secret=MY")
            runOnIdle { vm.save() }

            onNodeWithText("cancel").performClick()

            onNodeWithText("replace the otp of dev/github.com/alice?").assertDoesNotExist()
            assertEquals("pw\notpauth://totp/GitHub:alice-old?secret=MY\n", store.read(GITHUB))
            assertEquals(emptyList<String>(), store.git.messages)
        }

    private fun ComposeUiTest.showDecryptedForm(oldOtpLine: String): AddOtpViewModel {
        val preferences =
            AppPreferences(PreferenceDataStoreFactory.create(scope = scope) { File(tempDir.root, "app_prefs.preferences_pb") })
        runBlocking {
            store.write(GITHUB, "pw\n$oldOtpLine\n")
            preferences.setRemoteUrl("git@github.com:alice/store.git")
        }
        val vm =
            AddOtpViewModel(
                LINK,
                SavedStateHandle(),
                FakeSecretClipboard(),
                FakeBrowserClock(),
                store.passStore,
                store.writer,
                InsertPathChecker(store.writer::checkInsertPath),
                FakeSessionOperations(),
                preferences,
            )
        val unlocker = EntryUnlocker { store.decrypt(it) }
        setContent {
            CompositionLocalProvider(
                LocalActivity provides activity,
                LocalEntryUnlocker provides unlocker,
            ) {
                val state by vm.state.collectAsState()
                (state as? AddOtpUiState.Form)?.let { AddOtpForm(vm, it, onClose = {}) }
            }
        }
        waitUntil { vm.state.value is AddOtpUiState.Form }
        runOnIdle { vm.decrypt(unlocker) }
        waitUntil { (vm.state.value as? AddOtpUiState.Form)?.decrypted != null }
        return vm
    }

    private companion object {
        const val LINK = "otpauth://totp/GitHub:alice?secret=JBSWY3DPEHPK3PXP&issuer=GitHub"
        const val GITHUB = "dev/github.com/alice.gpg"
    }
}
