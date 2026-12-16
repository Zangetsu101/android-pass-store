// SPDX-License-Identifier: GPL-3.0-or-later
package com.zangetsu101.pass.browser.detail

import androidx.activity.compose.LocalActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.zangetsu101.pass.browser.platform.EntryUnlocker
import com.zangetsu101.pass.browser.platform.FakeBrowserClock
import com.zangetsu101.pass.browser.platform.FakeSecretClipboard
import com.zangetsu101.pass.browser.platform.LocalEntryUnlocker
import com.zangetsu101.pass.browser.unlock.UnlockState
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
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class EntryDetailScreenTest {
    @get:Rule val tempDir = TemporaryFolder()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
    private val store by lazy { TestPassStore(File(tempDir.root, "store"), scope, Dispatchers.Unconfined) }
    private val clipboard = FakeSecretClipboard()
    private var backCalls = 0

    /** Replaces the lifecycle that Navigation 3 gives each entry. */
    private val entryLifecycle =
        object : LifecycleOwner {
            val registry = LifecycleRegistry.createUnsafe(this).apply { currentState = Lifecycle.State.RESUMED }
            override val lifecycle: Lifecycle get() = registry
        }

    @After
    fun tearDown() {
        scope.cancel()
    }

    @Test
    fun `back locks the entry and keeps the decrypted content on screen while the entry pauses`() =
        runComposeUiTest {
            val vm = showDecryptedEntry()

            onNodeWithContentDescription("back").performClick()

            assertEquals(1, backCalls)
            assertEquals(UnlockState.Idle, vm.state.value.unlockState)
            onNodeWithText("reveal").assertIsDisplayed()
            onNodeWithText("decrypt").assertDoesNotExist()

            runOnIdle { entryLifecycle.registry.currentState = Lifecycle.State.STARTED }

            onNodeWithText("reveal").assertIsDisplayed()
        }

    @Test
    fun `a second back during the exit does nothing`() =
        runComposeUiTest {
            showDecryptedEntry()

            onNodeWithContentDescription("back").performClick()
            onNodeWithContentDescription("back").performClick()

            assertEquals(1, backCalls)
            onNodeWithText("reveal").assertIsDisplayed()
        }

    @Test
    fun `copy on the screen that the user left copies nothing`() =
        runComposeUiTest {
            showDecryptedEntry()

            onNodeWithContentDescription("back").performClick()
            onNodeWithText("copy").performClick()

            assertEquals(emptyList<Any>(), clipboard.copies)
        }

    @Test
    fun `a new visit to the screen that the user left shows the locked entry`() =
        runComposeUiTest {
            showDecryptedEntry()
            onNodeWithContentDescription("back").performClick()
            runOnIdle { entryLifecycle.registry.currentState = Lifecycle.State.STARTED }

            runOnIdle { entryLifecycle.registry.currentState = Lifecycle.State.RESUMED }

            onNodeWithText("decrypt").assertIsDisplayed()
            onNodeWithText("reveal").assertDoesNotExist()
        }

    private fun ComposeUiTest.showDecryptedEntry(): EntryDetailViewModel {
        val preferences =
            AppPreferences(PreferenceDataStoreFactory.create(scope = scope) { File(tempDir.root, "app_prefs.preferences_pb") })
        val entry = runBlocking { store.write("dev/github.com/alice.gpg", "pw\n") }
        val vm =
            EntryDetailViewModel(
                entry,
                clipboard,
                FakeBrowserClock(),
                FakeSessionOperations(),
                store.git,
                preferences,
                store.writer,
            )
        val unlocker = EntryUnlocker { store.decrypt(it) }
        val activity = Robolectric.buildActivity(FragmentActivity::class.java).create().get()
        setContent {
            CompositionLocalProvider(
                LocalActivity provides activity,
                LocalEntryUnlocker provides unlocker,
                LocalLifecycleOwner provides entryLifecycle,
            ) {
                EntryDetailScreen(vm, onBack = { backCalls++ }, sessionActive = true, onSessionRequired = {})
            }
        }
        waitUntil { vm.state.value.unlockState is UnlockState.Decrypted }
        return vm
    }
}
