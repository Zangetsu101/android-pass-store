// SPDX-License-Identifier: GPL-3.0-or-later
package com.zangetsu101.pass.browser

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.lifecycle.SavedStateHandle
import com.zangetsu101.pass.generator.GeneratorSettings
import com.zangetsu101.pass.passstore.EntryPath
import com.zangetsu101.pass.passstore.EntrySaveError
import com.zangetsu101.pass.passstore.EntryWriter
import com.zangetsu101.pass.passstore.PassEntry
import com.zangetsu101.pass.passstore.PassStore
import com.zangetsu101.pass.passstore.PasswordSource
import com.zangetsu101.pass.preferences.AppPreferences
import io.mockk.MockKMatcherScope
import io.mockk.Runs
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.mockkStatic
import io.mockk.unmockkObject
import io.mockk.unmockkStatic
import io.mockk.verify
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

@OptIn(ExperimentalCoroutinesApi::class)
class NewEntryViewModelTest {
    private val testDispatcher = StandardTestDispatcher()
    private val context = mockk<Context>(relaxed = true)
    private val clipboard = mockk<ClipboardManager>(relaxed = true)
    private val writer = mockk<EntryWriter>()
    private val preferences = mockk<AppPreferences>()
    private val path = EntryPath("dev/github.com")
    private val checker = mockk<EntryPathChecker>()
    private val index = MutableStateFlow(emptyList<PassEntry>())
    private val passStore = mockk<PassStore>(relaxed = true)

    /** The disk checks that run, by path. The test finishes each one when it needs to. */
    private val checks = mutableMapOf<String, CompletableDeferred<InsertPathCheck>>()

    @BeforeEach
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
        every { preferences.clipboardTimeoutSeconds } returns flowOf(30)
        every { context.getSystemService(Context.CLIPBOARD_SERVICE) } returns clipboard
        mockkStatic(ClipData::class)
        every { ClipData.newPlainText(any(), any()) } returns mockk(relaxed = true)
        mockkObject(ClipboardClearReceiver.Companion)
        every { ClipboardClearReceiver.cancel(any()) } just Runs
        every { ClipboardClearReceiver.schedule(any(), any()) } just Runs
        coEvery { writer.insert(any(), any(), any(), any(), any()) } just Runs
        every { passStore.index } returns index
        coEvery { checker.check(any()) } coAnswers { checks.getOrPut(firstArg<EntryPath>().value) { CompletableDeferred() }.await() }
    }

    private fun MockKMatcherScope.at(value: String) = match<EntryPath> { it.value == value }

    /** Opens the form at [initialPath] and finishes its check, so a save can start. */
    private fun TestScope.checkedViewModel(initialPath: String = path.value): NewEntryViewModel {
        val vm = createViewModel(initialPath)
        runCurrent()
        finishCheck(initialPath, InsertPathCheck.Available)
        runCurrent()
        return vm
    }

    private fun assertCheck(
        check: PathCheck,
        checkedPath: String?,
        result: InsertPathCheck?,
        pending: Boolean,
    ) {
        assertEquals(checkedPath, check.checked?.path?.value)
        assertSame(result, check.result)
        assertEquals(pending, check.pending)
    }

    private fun finishCheck(
        path: String,
        result: InsertPathCheck,
    ) {
        checks.getValue(path).complete(result)
    }

    @AfterEach
    fun tearDown() {
        Dispatchers.resetMain()
        unmockkStatic(ClipData::class)
        unmockkObject(ClipboardClearReceiver.Companion)
    }

    private fun createViewModel(
        initialPath: String = "",
        savedState: SavedStateHandle = SavedStateHandle(),
    ) = NewEntryViewModel(initialPath, savedState, context, writer, checker, passStore, preferences, NewEntryOrigin.Browser)

    @Test
    fun `the last result stays while the check of a new path runs`() =
        runTest(testDispatcher) {
            val vm = createViewModel("dev/github.com")
            runCurrent()
            finishCheck("dev/github.com", InsertPathCheck.Available)
            runCurrent()
            assertCheck(vm.pathCheck.value, "dev/github.com", InsertPathCheck.Available, pending = false)

            vm.updatePath("dev/gitlab.com")
            runCurrent()

            assertCheck(vm.pathCheck.value, "dev/github.com", InsertPathCheck.Available, pending = true)
        }

    @Test
    fun `a new path cancels the check of the old path`() =
        runTest(testDispatcher) {
            val vm = createViewModel("dev/github.com")
            runCurrent()

            vm.updatePath("dev/gitlab.com")
            runCurrent()
            finishCheck("dev/github.com", InsertPathCheck.Available)
            runCurrent()
            assertCheck(vm.pathCheck.value, checkedPath = null, result = null, pending = true)

            val digest = byteArrayOf(1, 2, 3)
            val existing = InsertPathCheck.Existing(digest)
            finishCheck("dev/gitlab.com", existing)
            runCurrent()
            assertCheck(vm.pathCheck.value, "dev/gitlab.com", existing, pending = false)
        }

    @Test
    fun `a stale result cannot start a save`() =
        runTest(testDispatcher) {
            val vm = checkedViewModel("dev/github.com")
            vm.updatePath("dev/gitlab.com")
            runCurrent()

            vm.save()
            runCurrent()

            coVerify(exactly = 0) { writer.insert(any(), any(), any(), any(), any()) }
            assertEquals(null, vm.replacement)
        }

    @Test
    fun `a check of the same path that runs again cannot start a save until it ends`() =
        runTest(testDispatcher) {
            val vm = checkedViewModel("dev/github.com")
            checks.clear()
            index.value = listOf(mockk<PassEntry>(relaxed = true))
            runCurrent()

            vm.save()
            runCurrent()
            coVerify(exactly = 0) { writer.insert(any(), any(), any(), any(), any()) }

            finishCheck("dev/github.com", InsertPathCheck.Available)
            runCurrent()
            vm.save()
            runCurrent()
            coVerify { writer.insert(at("dev/github.com"), null, any(), any(), any()) }
        }

    @Test
    fun `an existing entry waits for the replace and saves with the digest of the current check`() =
        runTest(testDispatcher) {
            val vm = createViewModel("dev/github.com")
            runCurrent()
            val digest = byteArrayOf(1, 2, 3)
            finishCheck("dev/github.com", InsertPathCheck.Existing(digest))
            runCurrent()

            vm.save()
            runCurrent()
            coVerify(exactly = 0) { writer.insert(any(), any(), any(), any(), any()) }
            assertEquals("dev/github.com", vm.replacement?.path?.value)

            vm.replace()
            runCurrent()
            coVerify { writer.insert(at("dev/github.com"), digest, any(), any(), any()) }
            assertEquals(null, vm.replacement)
        }

    @Test
    fun `a failed save checks the path again`() =
        runTest(testDispatcher) {
            val vm = checkedViewModel("dev/github.com")
            coEvery { writer.insert(any(), any(), any(), any(), any()) } throws EntrySaveError("entry changed on disk")
            checks.clear()

            vm.save()
            runCurrent()

            assertEquals("entry changed on disk", vm.error)
            assertCheck(vm.pathCheck.value, "dev/github.com", InsertPathCheck.Available, pending = true)
            coVerify(exactly = 2) { checker.check(at("dev/github.com")) }
        }

    @Test
    fun `an invalid path gets no check on disk`() =
        runTest(testDispatcher) {
            val vm = checkedViewModel("dev/github.com")

            vm.updatePath("email//gmail")
            runCurrent()

            assertCheck(vm.pathCheck.value, checkedPath = null, result = null, pending = false)
            coVerify(exactly = 0) { checker.check(at("email//gmail")) }
        }

    @Test
    fun `the path comes back after the process is killed but the secrets do not`() =
        runTest(testDispatcher) {
            val savedState = SavedStateHandle()
            val vm = createViewModel("dev/", savedState)
            val password = vm.draft.passwordDraft.password
            vm.updatePath("cards/visa")
            vm.updateCardNumber("4111111111111111")
            vm.updateNotes("cvv: 123")

            val restored = createViewModel("dev/", SavedStateHandle(savedState.keys().associateWith { savedState.get<Any>(it) }))

            assertEquals("cards/visa", restored.pathInput.value)
            assertEquals(EntryType.Card, restored.draft.type)
            assertEquals("", restored.draft.cardNumber)
            assertEquals("", restored.draft.notes)
            val saved = savedState.keys().map { savedState.get<Any>(it).toString() }
            assertTrue(saved.none { password in it || "4111111111111111" in it || "cvv: 123" in it })
        }

    @Test
    fun `the form opens with a default generated password and copies it after the save`() =
        runTest(testDispatcher) {
            val vm = checkedViewModel()
            val password = vm.draft.passwordDraft.password
            assertEquals(GeneratorSettings(), vm.draft.passwordDraft.settings)
            assertEquals(25, password.length)
            assertTrue(vm.draft.copyAfterSave)
            assertFalse(vm.draft.changed(path.value))

            vm.save()
            runCurrent()

            coVerify { writer.insert(at(path.value), null, password, "", PasswordSource.Generated) }
            verify { ClipData.newPlainText("password", password) }
            verify { ClipboardClearReceiver.schedule(context, 30_000L) }
            assertEquals("dev/github.com", vm.savedPath)
        }

    @Test
    fun `a typed password saves as given and the copy toggle can turn the copy off`() =
        runTest(testDispatcher) {
            val vm = checkedViewModel()
            vm.updatePassword("my own password")
            vm.toggleCopyAfterSave()

            vm.save()
            runCurrent()

            coVerify { writer.insert(at(path.value), null, "myownpassword", "", PasswordSource.Given) }
            verify(exactly = 0) { clipboard.setPrimaryClip(any()) }
        }

    @Test
    fun `the form keeps the password and the card number across a switch and saves only the visible one`() =
        runTest(testDispatcher) {
            val card = EntryPath("cards/visa")
            val vm = checkedViewModel(card.value)
            val password = vm.draft.passwordDraft.password
            vm.selectType(EntryType.Card)
            vm.updateCardNumber("4111 1111-1111 1111")
            vm.selectType(EntryType.Login)
            assertEquals(password, vm.draft.passwordDraft.password)
            vm.selectType(EntryType.Card)
            assertEquals("4111111111111111", vm.draft.cardNumber)

            vm.save()
            runCurrent()

            coVerify { writer.insert(at(card.value), null, "4111111111111111", "", PasswordSource.Given) }
            verify(exactly = 0) { clipboard.setPrimaryClip(any()) }
            assertEquals("", vm.draft.cardNumber)
        }

    @Test
    fun `a card cannot be saved without a number but a failed checksum does not block the save`() =
        runTest(testDispatcher) {
            val card = EntryPath("cards/visa")
            val vm = checkedViewModel(card.value)
            vm.save()
            runCurrent()
            coVerify(exactly = 0) { writer.insert(any(), any(), any(), any(), any()) }

            vm.updateCardNumber("4111111111111112")
            vm.save()
            runCurrent()
            coVerify { writer.insert(at(card.value), null, "4111111111111112", "", PasswordSource.Given) }
        }

    @Test
    fun `a login cannot be saved in a Card Folder`() =
        runTest(testDispatcher) {
            val card = EntryPath("cards/visa")
            val vm = checkedViewModel(card.value)
            vm.selectType(EntryType.Login)
            assertEquals("choose a folder for login entries", vm.draft.pathError(card))

            vm.save()
            runCurrent()

            coVerify(exactly = 0) { writer.insert(any(), any(), any(), any(), any()) }
            vm.selectType(EntryType.Card)
            assertEquals(null, vm.draft.pathError(card))
        }
}
