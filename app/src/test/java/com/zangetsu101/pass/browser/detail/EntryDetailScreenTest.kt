// SPDX-License-Identifier: GPL-3.0-or-later
package com.zangetsu101.pass.browser.detail

import android.app.Activity
import androidx.activity.OnBackPressedDispatcher
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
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
import kotlinx.coroutines.CompletableDeferred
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
class EntryDetailScreenTest {
    @get:Rule val tempDir = TemporaryFolder()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
    private val store by lazy { TestPassStore(File(tempDir.root, "store"), scope, Dispatchers.Unconfined) }
    private val clipboard = FakeSecretClipboard()
    private var backCalls = 0
    private var backDispatcher: OnBackPressedDispatcher? = null

    private val activity =
        object : Activity(), LifecycleOwner {
            val registry = LifecycleRegistry.createUnsafe(this).apply { currentState = Lifecycle.State.RESUMED }
            override val lifecycle: Lifecycle get() = registry
        }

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
    fun `the decrypted entry stays on screen when Navigation 3 drops the entry lifecycle on pop`() =
        runComposeUiTest {
            showDecryptedEntry()

            onNodeWithContentDescription("back").performClick()
            runOnIdle { entryLifecycle.registry.currentState = Lifecycle.State.CREATED }

            assertEquals(1, backCalls)
            onNodeWithText("reveal").assertIsDisplayed()
            onNodeWithText("decrypt").assertDoesNotExist()
        }

    @Test
    fun `the decrypted entry stays on screen while the activity is paused`() =
        runComposeUiTest {
            showDecryptedEntry()

            runOnIdle { activity.registry.currentState = Lifecycle.State.STARTED }

            onNodeWithText("reveal").assertIsDisplayed()
            onNodeWithText("decrypt").assertDoesNotExist()
        }

    @Test
    fun `a stopped activity shows the locked entry`() =
        runComposeUiTest {
            showDecryptedEntry()

            runOnIdle { activity.registry.currentState = Lifecycle.State.CREATED }

            onNodeWithText("decrypt").assertIsDisplayed()
            onNodeWithText("reveal").assertDoesNotExist()
        }

    @Test
    fun `system back leaves the entry when not deleting`() =
        runComposeUiTest {
            showDecryptedEntry()

            runOnIdle { checkNotNull(backDispatcher).onBackPressed() }

            assertEquals(1, backCalls)
        }

    @Test
    fun `back during a delete does nothing`() =
        runComposeUiTest {
            val pendingDelete = CompletableDeferred<Unit>()
            store.git.commitAnswer = { pendingDelete.await() }
            val vm = showDecryptedEntry()
            runOnIdle {
                vm.requestDelete()
                vm.confirmDelete()
            }
            waitUntil { vm.state.value.deletion == EntryDeletion.Deleting }

            onNodeWithContentDescription("back").performClick()
            runOnIdle { checkNotNull(backDispatcher).onBackPressed() }

            assertEquals(0, backCalls)
            pendingDelete.complete(Unit)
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
        setContent {
            backDispatcher = LocalOnBackPressedDispatcherOwner.current?.onBackPressedDispatcher
            BackHandler(onBack = { backCalls++ })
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
