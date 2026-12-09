// SPDX-License-Identifier: GPL-3.0-or-later
package com.zangetsu101.pass.browser.create

import androidx.lifecycle.SavedStateHandle
import com.zangetsu101.pass.browser.editor.assertPlan
import com.zangetsu101.pass.browser.platform.FakeSecretClipboard
import com.zangetsu101.pass.browser.platform.SecretCopy
import com.zangetsu101.pass.generator.GeneratorSettings
import com.zangetsu101.pass.passstore.EntryPath
import com.zangetsu101.pass.passstore.EntrySaveError
import com.zangetsu101.pass.passstore.EntryType
import com.zangetsu101.pass.passstore.EntryWriter
import com.zangetsu101.pass.passstore.InsertPathCheck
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
import java.io.File

@OptIn(ExperimentalCoroutinesApi::class)
class NewEntryViewModelTest {
    private val testDispatcher = StandardTestDispatcher()
    private val clipboard = FakeSecretClipboard()
    private val writer = mockk<EntryWriter>()
    private val preferences = mockk<AppPreferences>()
    private val path = EntryPath("dev/github.com")
    private val index = MutableStateFlow(emptyList<PassEntry>())
    private val folders = MutableStateFlow(emptySet<String>())
    private val passStore = mockk<PassStore>(relaxed = true)

    /** The disk checks that run, by path. The test finishes each one when it needs to. */
    private val checks = mutableMapOf<String, CompletableDeferred<InsertPathCheck>>()

    @BeforeEach
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
        every { preferences.clipboardTimeoutSeconds } returns flowOf(30)
        coEvery { writer.insert(any(), any(), any(), any(), any()) } just Runs
        every { passStore.index } returns index
        every { passStore.folders } returns folders
        coEvery { writer.checkInsertPath(any()) } coAnswers
            { checks.getOrPut(firstArg<EntryPath>().value) { CompletableDeferred() }.await() }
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
        assertSame(result, check.lastResult)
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
    }

    private fun createViewModel(
        initialPath: String = "",
        savedState: SavedStateHandle = SavedStateHandle(),
        policy: CreateEntryPolicy = CreateEntryPolicy.Browser,
    ) = NewEntryViewModel(initialPath, savedState, clipboard, writer, passStore, preferences, policy)

    private fun entry(path: String) =
        PassEntry("$path.gpg", domain = null, username = path.substringAfterLast('/'), encryptedFile = File(path))

    @Test
    fun `the last result stays while the check of a new path runs`() =
        runTest(testDispatcher) {
            val vm = createViewModel("dev/github.com")
            runCurrent()
            finishCheck("dev/github.com", InsertPathCheck.Available)
            runCurrent()
            assertCheck(vm.state.value.pathCheck, "dev/github.com", InsertPathCheck.Available, pending = false)

            vm.updatePath("dev/gitlab.com")
            runCurrent()

            assertCheck(vm.state.value.pathCheck, "dev/github.com", InsertPathCheck.Available, pending = true)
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
            assertCheck(vm.state.value.pathCheck, checkedPath = null, result = null, pending = true)

            val digest = byteArrayOf(1, 2, 3)
            val existing = InsertPathCheck.Existing(digest)
            finishCheck("dev/gitlab.com", existing)
            runCurrent()
            assertCheck(vm.state.value.pathCheck, "dev/gitlab.com", existing, pending = false)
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
            assertEquals(null, vm.state.value.replacement)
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
            assertEquals(
                "dev/github.com",
                vm.state.value.replacement
                    ?.path
                    ?.value,
            )

            vm.replace()
            runCurrent()
            coVerify { writer.insert(at("dev/github.com"), digest, any(), any(), any()) }
            assertEquals(null, vm.state.value.replacement)
        }

    @Test
    fun `a failed save checks the path again`() =
        runTest(testDispatcher) {
            val vm = checkedViewModel("dev/github.com")
            coEvery { writer.insert(any(), any(), any(), any(), any()) } throws EntrySaveError("entry changed on disk")
            checks.clear()

            vm.save()
            runCurrent()

            assertEquals("entry changed on disk", vm.state.value.error)
            assertCheck(vm.state.value.pathCheck, "dev/github.com", InsertPathCheck.Available, pending = true)
            coVerify(exactly = 2) { writer.checkInsertPath(at("dev/github.com")) }
        }

    @Test
    fun `an invalid path gets no check on disk`() =
        runTest(testDispatcher) {
            val vm = checkedViewModel("dev/github.com")

            vm.updatePath("email//gmail")
            runCurrent()

            assertCheck(vm.state.value.pathCheck, checkedPath = null, result = null, pending = false)
            coVerify(exactly = 0) { writer.checkInsertPath(at("email//gmail")) }
        }

    @Test
    fun `the path comes back after the process is killed but the secrets do not`() =
        runTest(testDispatcher) {
            val savedState = SavedStateHandle()
            val vm = createViewModel("dev/", savedState)
            val password = vm.state.value.draft.passwordDraft.password
            vm.updatePath("cards/visa")
            vm.updateCardNumber("4111111111111111")
            vm.updateNotes("cvv: 123")

            val restored = createViewModel("dev/", SavedStateHandle(savedState.keys().associateWith { savedState.get<Any>(it) }))

            assertEquals("cards/visa", restored.state.value.pathInput)
            assertEquals(EntryType.Card, restored.state.value.draft.type)
            assertEquals("", restored.state.value.draft.cardNumber)
            assertEquals("", restored.state.value.draft.notes)
            val saved = savedState.keys().map { savedState.get<Any>(it).toString() }
            assertTrue(saved.none { password in it || "4111111111111111" in it || "cvv: 123" in it })
        }

    @Test
    fun `the form opens with a default generated password and copies it after the save`() =
        runTest(testDispatcher) {
            val vm = checkedViewModel()
            val password = vm.state.value.draft.passwordDraft.password
            assertEquals(GeneratorSettings(), vm.state.value.draft.passwordDraft.settings)
            assertEquals(25, password.length)
            assertTrue(vm.state.value.draft.copyAfterSave)
            assertFalse(vm.state.value.changed)

            vm.save()
            runCurrent()

            coVerify { writer.insert(at(path.value), null, password, "", PasswordSource.Generated) }
            assertEquals(listOf(SecretCopy("password", password, 30_000L)), clipboard.copies)
            assertEquals("dev/github.com", vm.state.value.savedPath)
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
            assertTrue(clipboard.copies.isEmpty())
        }

    @Test
    fun `the form keeps the password and the card number across a switch and saves only the visible one`() =
        runTest(testDispatcher) {
            val card = EntryPath("cards/visa")
            val vm = checkedViewModel(card.value)
            val password = vm.state.value.draft.passwordDraft.password
            vm.selectType(EntryType.Card)
            vm.updateCardNumber("4111 1111-1111 1111")
            vm.selectType(EntryType.Login)
            assertEquals(password, vm.state.value.draft.passwordDraft.password)
            vm.selectType(EntryType.Card)
            assertEquals("4111111111111111", vm.state.value.draft.cardNumber)

            vm.save()
            runCurrent()

            coVerify { writer.insert(at(card.value), null, "4111111111111111", "", PasswordSource.Given) }
            assertTrue(clipboard.copies.isEmpty())
            assertEquals("", vm.state.value.draft.cardNumber)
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
            assertEquals("choose a folder for login entries", vm.state.value.pathError)

            vm.save()
            runCurrent()

            coVerify(exactly = 0) { writer.insert(any(), any(), any(), any(), any()) }
            vm.selectType(EntryType.Card)
            assertEquals(null, vm.state.value.pathError)
        }

    @Test
    fun `the store index tells if the entry exists until the check of the current path ends`() =
        runTest(testDispatcher) {
            index.value = listOf(entry("dev/github.com"))
            val vm = createViewModel("dev/github.com")
            runCurrent()
            assertTrue(vm.state.value.pathExists)
            assertFalse(vm.state.value.canSave)

            finishCheck("dev/github.com", InsertPathCheck.Available)
            runCurrent()
            assertFalse(vm.state.value.pathExists)
            assertTrue(vm.state.value.canSave)

            vm.updatePath("dev/gitlab.com")
            runCurrent()
            assertFalse(vm.state.value.pathExists)
            assertTrue(vm.state.value.canSave)

            checks.remove("dev/github.com")
            vm.updatePath("dev/github.com")
            runCurrent()
            assertTrue(vm.state.value.pathExists)
        }

    @Test
    fun `an existing entry changes the save plan to overwrite it`() =
        runTest(testDispatcher) {
            val vm = createViewModel("dev/github.com")
            runCurrent()
            val password = vm.state.value.draft.passwordDraft.password
            assertPlan(vm.state.value.savePlan, "pass generate -c dev/github.com", PasswordSource.Generated, password)

            finishCheck("dev/github.com", InsertPathCheck.Existing(byteArrayOf(1)))
            runCurrent()

            assertTrue(vm.state.value.pathExists)
            assertEquals(null, vm.state.value.pathError)
            assertTrue(vm.state.value.canSave)
            assertPlan(vm.state.value.savePlan, "pass generate -c -f dev/github.com", PasswordSource.Generated, password)
        }

    @Test
    fun `a check that cannot run shows its message and blocks the save`() =
        runTest(testDispatcher) {
            val vm = createViewModel("dev/github.com")
            runCurrent()

            finishCheck("dev/github.com", InsertPathCheck.Unavailable("couldn't check the entry path"))
            runCurrent()

            assertEquals("couldn't check the entry path", vm.state.value.pathError)
            assertFalse(vm.state.value.canSave)
        }

    @Test
    fun `an invalid path shows its error only after the user types a path`() =
        runTest(testDispatcher) {
            val vm = createViewModel("")
            assertEquals(null, vm.state.value.pathError)

            vm.updatePath("email//gmail")

            assertEquals("path has an empty segment", vm.state.value.pathError)
            assertFalse(vm.state.value.canSave)
        }

    @Test
    fun `the browser suggests folders and entries but autofill suggests only folders`() =
        runTest(testDispatcher) {
            index.value = listOf(entry("dev/github.com"), entry("github"))
            folders.value = setOf("dev", "github-old")

            val browser = createViewModel("git")
            val autofill = createViewModel("git", policy = CreateEntryPolicy.autofillLogin())

            assertEquals(
                listOf("github-old", "dev/github.com", "github"),
                browser.state.value.suggestions
                    .map { it.path },
            )
            assertEquals(
                listOf("github-old"),
                autofill.state.value.suggestions
                    .map { it.path },
            )
            assertEquals("new entry · 2 in store", browser.state.value.pathHint)
        }

    @Test
    fun `autofill cannot save over an existing entry`() =
        runTest(testDispatcher) {
            val vm = createViewModel("dev/github.com", policy = CreateEntryPolicy.autofillLogin())
            runCurrent()

            finishCheck("dev/github.com", InsertPathCheck.Existing(byteArrayOf(1)))
            runCurrent()

            assertEquals("entry already exists", vm.state.value.pathError)
            assertFalse(vm.state.value.canSave)
            assertFalse(vm.state.value.draft.copyAfterSave)
            assertFalse(vm.state.value.allowTypeSwitch)
        }

    @Test
    fun `a card outside a Card Folder warns in the browser and blocks the save in autofill`() =
        runTest(testDispatcher) {
            val browser = createViewModel("dev/visa")
            browser.selectType(EntryType.Card)
            val autofill = createViewModel("dev/visa", policy = CreateEntryPolicy.autofillCard(requiresSecurityCode = false))

            assertTrue(browser.state.value.cardFolderWarning)
            assertEquals(null, browser.state.value.pathError)
            assertTrue(autofill.state.value.cardFolderWarning)
            assertEquals("choose a card folder", autofill.state.value.pathError)
        }

    @Test
    fun `a cvv-only form shows the missing security code until a save fails`() =
        runTest(testDispatcher) {
            val vm = createViewModel("cards/visa", policy = CreateEntryPolicy.autofillCard(requiresSecurityCode = true))
            runCurrent()
            finishCheck("cards/visa", InsertPathCheck.Available)
            runCurrent()
            vm.updateCardNumber("4111111111111111")
            assertEquals("enter a security code in the notes", vm.state.value.footerError)
            assertFalse(vm.state.value.canSave)

            vm.updateNotes("cvv: 123\nexp: 12/30")
            assertEquals(null, vm.state.value.footerError)
            assertEquals(2, vm.state.value.noteLineCount)
            assertTrue(vm.state.value.canSave)

            coEvery { writer.insert(any(), any(), any(), any(), any()) } throws EntrySaveError("entry changed on disk")
            vm.save()
            runCurrent()

            assertEquals("entry changed on disk", vm.state.value.footerError)
        }

    @Test
    fun `the form is disabled while it saves and after the save`() =
        runTest(testDispatcher) {
            val vm = checkedViewModel()
            val done = CompletableDeferred<Unit>()
            coEvery { writer.insert(any(), any(), any(), any(), any()) } coAnswers { done.await() }

            vm.save()
            runCurrent()
            assertTrue(vm.state.value.saving)
            assertFalse(vm.state.value.enabled)
            assertFalse(vm.state.value.canSave)

            done.complete(Unit)
            runCurrent()
            assertFalse(vm.state.value.saving)
            assertFalse(vm.state.value.enabled)
            assertEquals("", vm.state.value.draft.passwordDraft.password)
        }

    @Test
    fun `the form changes when the user edits the path`() =
        runTest(testDispatcher) {
            val vm = createViewModel("dev/")
            assertFalse(vm.state.value.changed)

            vm.updatePath("dev/github.com")

            assertTrue(vm.state.value.changed)
        }
}
