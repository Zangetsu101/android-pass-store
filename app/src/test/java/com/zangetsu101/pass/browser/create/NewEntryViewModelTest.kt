// SPDX-License-Identifier: GPL-3.0-or-later
package com.zangetsu101.pass.browser.create

import androidx.lifecycle.SavedStateHandle
import com.zangetsu101.pass.browser.editor.assertPlan
import com.zangetsu101.pass.browser.platform.FakeSecretClipboard
import com.zangetsu101.pass.browser.platform.SecretCopy
import com.zangetsu101.pass.passstore.EntryPath
import com.zangetsu101.pass.passstore.EntryType
import com.zangetsu101.pass.passstore.InsertPathCheck
import com.zangetsu101.pass.passstore.InsertPathChecker
import com.zangetsu101.pass.passstore.PasswordSource
import com.zangetsu101.pass.preferences.AppPreferences
import com.zangetsu101.pass.testing.TestPassStore
import com.zangetsu101.pass.testing.testAppPreferences
import com.zangetsu101.pass.testing.testPassStore
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.security.MessageDigest

@OptIn(ExperimentalCoroutinesApi::class)
class NewEntryViewModelTest {
    private val testDispatcher = StandardTestDispatcher()

    @TempDir lateinit var tempDir: File

    private lateinit var store: TestPassStore
    private lateinit var preferences: AppPreferences
    private lateinit var pathChecks: GatedPathChecker
    private val clipboard = FakeSecretClipboard()

    @BeforeEach
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
    }

    @AfterEach
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun newEntryTest(body: suspend TestScope.() -> Unit) =
        runTest(testDispatcher) {
            store = testPassStore(tempDir)
            preferences = testAppPreferences(tempDir)
            pathChecks = GatedPathChecker(store.writer::checkInsertPath)
            body()
        }

    /**
     * Runs the real path check of [EntryWriter][com.zangetsu101.pass.passstore.EntryWriter] only after the test calls [finish].
     * Each check of a path waits for its own [finish].
     */
    private class GatedPathChecker(
        private val real: InsertPathChecker,
    ) : InsertPathChecker {
        private val gates = mutableMapOf<String, CompletableDeferred<Unit>>()

        override suspend fun checkInsertPath(path: EntryPath): InsertPathCheck {
            val gate = gates.getOrPut(path.value) { CompletableDeferred() }
            gate.await()
            gates.remove(path.value, gate)
            return real.checkInsertPath(path)
        }

        fun finish(path: String) {
            gates.getOrPut(path) { CompletableDeferred() }.complete(Unit)
        }
    }

    private fun createViewModel(
        initialPath: String = "",
        savedState: SavedStateHandle = SavedStateHandle(),
        policy: CreateEntryPolicy = CreateEntryPolicy.Browser,
    ) = NewEntryViewModel(initialPath, savedState, clipboard, store.writer, pathChecks, store.passStore, preferences, policy)

    private data class PathFieldView(
        val error: String?,
        val exists: Boolean,
        val hint: String,
        val suggestions: List<PathSuggestion>,
    )

    private fun TestScope.finishCheck(path: String) {
        pathChecks.finish(path)
        runCurrent()
    }

    private fun TestScope.checkedViewModel(
        initialPath: String = PATH,
        policy: CreateEntryPolicy = CreateEntryPolicy.Browser,
    ): NewEntryViewModel {
        val vm = createViewModel(initialPath, policy = policy)
        runCurrent()
        finishCheck(initialPath)
        return vm
    }

    private suspend fun indexFiles(vararg paths: String) {
        paths.forEach(store::addFile)
        store.passStore.buildIndex()
    }

    /** Indexes an entry at [path] and then deletes its file, so the index and the disk disagree. */
    private suspend fun indexedButGoneFromDisk(path: String) {
        indexFiles(gpgPath(path))
        File(store.root, gpgPath(path)).delete()
    }

    private fun SavedStateHandle.afterProcessDeath() = SavedStateHandle(keys().associateWith { get<Any>(it) })

    private fun gpgPath(path: String) = "$path.gpg"

    private fun describe(result: InsertPathCheck?) =
        when (result) {
            null -> null
            InsertPathCheck.Available -> "available"
            is InsertPathCheck.Existing -> "existing ${hex(result.digest)}"
            is InsertPathCheck.Unavailable -> "unavailable: ${result.message}"
        }

    private fun hex(bytes: ByteArray) = bytes.joinToString("") { "%02x".format(it) }

    /** The description of the check result for the entry file at [path]. */
    private fun existing(path: String) =
        "existing ${hex(MessageDigest.getInstance("SHA-256").digest(File(store.root, gpgPath(path)).readBytes()))}"

    private fun assertCheck(
        check: PathCheck,
        checkedPath: String?,
        result: String?,
        pending: Boolean,
    ) {
        assertEquals(checkedPath, check.checked?.path?.value)
        assertEquals(result, describe(check.lastResult))
        assertEquals(pending, check.pending)
    }

    @Test
    fun `the last result stays while the check of a new path runs`() =
        newEntryTest {
            val vm = checkedViewModel("dev/github.com")
            assertCheck(vm.state.value.liveStore.pathCheck, "dev/github.com", "available", pending = false)

            vm.updatePath("dev/gitlab.com")
            runCurrent()

            assertCheck(vm.state.value.liveStore.pathCheck, "dev/github.com", "available", pending = true)
        }

    @Test
    fun `a new path cancels the check of the old path`() =
        newEntryTest {
            store.write(gpgPath("dev/gitlab.com"), "old password")
            val vm = createViewModel("dev/github.com")
            runCurrent()

            vm.updatePath("dev/gitlab.com")
            runCurrent()
            finishCheck("dev/github.com")
            assertCheck(vm.state.value.liveStore.pathCheck, checkedPath = null, result = null, pending = true)

            finishCheck("dev/gitlab.com")
            assertCheck(vm.state.value.liveStore.pathCheck, "dev/gitlab.com", existing("dev/gitlab.com"), pending = false)
        }

    @Test
    fun `a stale result cannot start a save`() =
        newEntryTest {
            val vm = checkedViewModel("dev/github.com")
            vm.updatePath("dev/gitlab.com")
            runCurrent()

            vm.save()
            runCurrent()

            assertFalse(store.exists(gpgPath("dev/github.com")))
            assertFalse(store.exists(gpgPath("dev/gitlab.com")))
            assertEquals(null, vm.state.value.replacement)
        }

    @Test
    fun `a check of the same path that runs again cannot start a save until it ends`() =
        newEntryTest {
            val vm = checkedViewModel("dev/github.com")
            indexFiles(gpgPath("dev/gitlab.com"))
            runCurrent()

            vm.save()
            runCurrent()
            assertFalse(store.exists(gpgPath("dev/github.com")))

            finishCheck("dev/github.com")
            val password = vm.state.value.draft.passwordDraft.password
            vm.save()
            runCurrent()
            assertEquals("$password\n", store.read(gpgPath("dev/github.com")))
        }

    @Test
    fun `an existing entry waits for the replace and then saves over it`() =
        newEntryTest {
            store.write(gpgPath(PATH), "old password")
            val vm = checkedViewModel()
            vm.updatePassword("new password")

            vm.save()
            runCurrent()
            assertEquals("old password", store.read(gpgPath(PATH)))
            assertEquals(
                PATH,
                vm.state.value.replacement
                    ?.path
                    ?.value,
            )

            vm.replace()
            runCurrent()
            assertEquals("newpassword\n", store.read(gpgPath(PATH)))
            assertEquals(null, vm.state.value.replacement)
        }

    @Test
    fun `a save that finds a new entry on disk shows the error and checks the path again`() =
        newEntryTest {
            val vm = checkedViewModel()
            store.write(gpgPath(PATH), "saved elsewhere")

            vm.save()
            runCurrent()

            assertEquals("entry changed on disk · check the path and try again", vm.state.value.error)
            assertEquals("saved elsewhere", store.read(gpgPath(PATH)))
            assertCheck(vm.state.value.liveStore.pathCheck, PATH, "available", pending = true)

            finishCheck(PATH)
            assertTrue(vm.state.value.pathExists)
        }

    @Test
    fun `an invalid path gets no check on disk`() =
        newEntryTest {
            val vm = checkedViewModel("dev/github.com")

            vm.updatePath("email//gmail")
            runCurrent()

            assertCheck(vm.state.value.liveStore.pathCheck, checkedPath = null, result = null, pending = false)
        }

    @Test
    fun `the path comes back after the process is killed but the secrets do not`() =
        newEntryTest {
            val savedState = SavedStateHandle()
            val vm = createViewModel("dev/", savedState)
            val password = vm.state.value.draft.passwordDraft.password
            vm.updatePath("cards/visa")
            vm.updateCardNumber("4111111111111111")
            vm.updateNotes("cvv: 123")

            val restored = createViewModel("dev/", savedState.afterProcessDeath())

            assertEquals("cards/visa", restored.state.value.pathInput)
            assertEquals(EntryType.Card, restored.state.value.draft.type)
            assertEquals("", restored.state.value.draft.cardNumber)
            assertEquals("", restored.state.value.draft.notes)
            val saved = savedState.keys().map { savedState.get<Any>(it).toString() }
            assertTrue(saved.none { password in it || "4111111111111111" in it || "cvv: 123" in it })
        }

    @Test
    fun `the form opens with a generated password and copies it after the save`() =
        newEntryTest {
            preferences.setClipboardTimeout(30)
            val vm = checkedViewModel()
            val password = vm.state.value.draft.passwordDraft.password
            assertTrue(vm.state.value.draft.copyAfterSave)
            assertFalse(vm.state.value.changed)

            vm.save()
            runCurrent()

            assertEquals("$password\n", store.read(gpgPath(PATH)))
            assertEquals(listOf("Add generated password for dev/github.com."), store.git.messages)
            assertEquals(listOf(SecretCopy("password", password, 30_000L)), clipboard.copies)
            assertEquals(PATH, vm.state.value.savedPath)
        }

    @Test
    fun `a typed password saves as given and the copy toggle can turn the copy off`() =
        newEntryTest {
            val vm = checkedViewModel()
            vm.updatePassword("my own password")
            vm.toggleCopyAfterSave()

            vm.save()
            runCurrent()

            assertEquals("myownpassword\n", store.read(gpgPath(PATH)))
            assertEquals(listOf("Add given password for dev/github.com to store."), store.git.messages)
            assertTrue(clipboard.copies.isEmpty())
        }

    @Test
    fun `the notes save on the lines below the password and the text ends with a newline`() =
        newEntryTest {
            val vm = checkedViewModel()
            vm.updatePassword("hunter2")
            vm.updateNotes("username: alice\nurl: github.com")

            vm.save()
            runCurrent()

            assertEquals("hunter2\nusername: alice\nurl: github.com\n", store.read(gpgPath(PATH)))
        }

    @Test
    fun `the form keeps the password and the card number across a switch and saves only the visible one`() =
        newEntryTest {
            val vm = checkedViewModel(CARD)
            val password = vm.state.value.draft.passwordDraft.password
            vm.selectType(EntryType.Card)
            vm.updateCardNumber("4111 1111-1111 1111")
            vm.selectType(EntryType.Login)
            assertEquals(password, vm.state.value.draft.passwordDraft.password)
            vm.selectType(EntryType.Card)
            assertEquals("4111111111111111", vm.state.value.draft.cardNumber)

            vm.save()
            runCurrent()

            assertEquals("4111111111111111\n", store.read(gpgPath(CARD)))
            assertTrue(clipboard.copies.isEmpty())
            assertEquals("", vm.state.value.draft.cardNumber)
        }

    @Test
    fun `a card cannot be saved without a number but a failed checksum does not block the save`() =
        newEntryTest {
            val vm = checkedViewModel(CARD)
            vm.save()
            runCurrent()
            assertFalse(store.exists(gpgPath(CARD)))

            vm.updateCardNumber("4111111111111112")
            vm.save()
            runCurrent()

            assertEquals("4111111111111112\n", store.read(gpgPath(CARD)))
        }

    @Test
    fun `a login cannot be saved in a Card Folder`() =
        newEntryTest {
            val vm = checkedViewModel(CARD)
            vm.selectType(EntryType.Login)
            assertEquals("choose a folder for login entries", vm.state.value.pathError)

            vm.save()
            runCurrent()

            assertFalse(store.exists(gpgPath(CARD)))
            vm.selectType(EntryType.Card)
            assertEquals(null, vm.state.value.pathError)
        }

    @Test
    fun `the store index tells if the entry exists until the check of the current path ends`() =
        newEntryTest {
            indexedButGoneFromDisk("dev/github.com")
            val vm = createViewModel("dev/github.com")
            runCurrent()
            assertTrue(vm.state.value.pathExists)
            assertFalse(vm.state.value.canSave)

            finishCheck("dev/github.com")
            assertFalse(vm.state.value.pathExists)
            assertTrue(vm.state.value.canSave)

            vm.updatePath("dev/gitlab.com")
            runCurrent()
            assertFalse(vm.state.value.pathExists)
            assertTrue(vm.state.value.canSave)

            vm.updatePath("dev/github.com")
            runCurrent()
            assertTrue(vm.state.value.pathExists)
        }

    @Test
    fun `an existing entry changes the save plan to overwrite it`() =
        newEntryTest {
            store.write(gpgPath(PATH), "old password")
            val vm = createViewModel(PATH)
            runCurrent()
            val password = vm.state.value.draft.passwordDraft.password
            assertPlan(vm.state.value.savePlan, "pass generate -c dev/github.com", PasswordSource.Generated, password)

            finishCheck(PATH)

            assertTrue(vm.state.value.pathExists)
            assertEquals(null, vm.state.value.pathError)
            assertTrue(vm.state.value.canSave)
            assertPlan(vm.state.value.savePlan, "pass generate -c -f dev/github.com", PasswordSource.Generated, password)
        }

    @Test
    fun `a folder at the path shows its message and blocks the save`() =
        newEntryTest {
            File(store.root, gpgPath(PATH)).mkdirs()

            val vm = checkedViewModel()

            assertEquals("path is already in use", vm.state.value.pathError)
            assertFalse(vm.state.value.canSave)
        }

    @Test
    fun `a folder path that the form opens with shows its error only after the user changes it`() =
        newEntryTest {
            val vm = createViewModel("github.com/", policy = CreateEntryPolicy.autofillLogin())
            assertEquals(null, vm.state.value.pathError)

            vm.updatePath("github.com//")
            assertEquals("path has an empty segment", vm.state.value.pathError)

            vm.updatePath("")
            assertEquals(null, vm.state.value.pathError)
        }

    @Test
    fun `an invalid path that the form opens with shows its error at once`() =
        newEntryTest {
            assertEquals("path has an invalid character", createViewModel("a:b").state.value.pathError)
        }

    @Test
    fun `a changed path is still changed after the process is killed`() =
        newEntryTest {
            val savedState = SavedStateHandle()
            createViewModel("github.com/", savedState).updatePath("github.com//")

            val restored = createViewModel("github.com/", savedState.afterProcessDeath())

            assertEquals("path has an empty segment", restored.state.value.pathError)
            assertTrue(restored.state.value.changed)
        }

    @Test
    fun `the path field follows a change of the store while the form is open`() =
        newEntryTest {
            val vm = checkedViewModel()

            indexFiles(gpgPath("dev/gitlab.com"))
            runCurrent()

            assertEquals("new in dev/ · 1 entries there", vm.state.value.pathHint)
        }

    @Test
    fun `the path field in autofill does not react to the entry that the form saves`() =
        newEntryTest {
            assertEquals(setOf(NEW_PATH_FIELD), pathFieldsDuringSave(CreateEntryPolicy.autofillLogin()))
        }

    @Test
    fun `the path field in the browser does not react to the entry that the form saves`() =
        newEntryTest {
            assertEquals(setOf(NEW_PATH_FIELD), pathFieldsDuringSave(CreateEntryPolicy.Browser))
        }

    private fun TestScope.pathFieldsDuringSave(policy: CreateEntryPolicy): Set<PathFieldView> {
        val vm = checkedViewModel(policy = policy)
        val shown = mutableSetOf<PathFieldView>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            vm.state.collect { shown += PathFieldView(it.pathError, it.pathExists, it.pathHint, it.suggestions) }
        }
        vm.save()
        runCurrent()
        finishCheck(PATH)
        assertEquals(PATH, vm.state.value.savedPath)
        return shown
    }

    @Test
    fun `the browser suggests folders and entries but autofill suggests only folders`() =
        newEntryTest {
            File(store.root, "github-old").mkdirs()
            indexFiles(gpgPath("dev/github.com"), gpgPath("github"))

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
        newEntryTest {
            store.write(gpgPath(PATH), "old password")

            val vm = checkedViewModel(policy = CreateEntryPolicy.autofillLogin())

            assertEquals("entry already exists", vm.state.value.pathError)
            assertFalse(vm.state.value.canSave)
            assertFalse(vm.state.value.draft.copyAfterSave)
            assertFalse(vm.state.value.allowTypeSwitch)
        }

    @Test
    fun `a card outside a Card Folder warns in the browser and blocks the save in autofill`() =
        newEntryTest {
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
        newEntryTest {
            val vm = checkedViewModel(CARD, CreateEntryPolicy.autofillCard(requiresSecurityCode = true))
            vm.updateCardNumber("4111111111111111")
            assertEquals("enter a security code in the notes", vm.state.value.footerError)
            assertFalse(vm.state.value.canSave)

            vm.updateNotes("cvv: 123\nexp: 12/30")
            assertEquals(null, vm.state.value.footerError)
            assertEquals(2, vm.state.value.noteLineCount)
            assertTrue(vm.state.value.canSave)

            store.write(gpgPath(CARD), "saved elsewhere")
            vm.save()
            runCurrent()

            assertEquals("entry changed on disk · check the path and try again", vm.state.value.footerError)
        }

    @Test
    fun `the form is disabled while it saves and after the save`() =
        newEntryTest {
            val vm = checkedViewModel()

            vm.save()
            assertTrue(vm.state.value.saving)
            assertFalse(vm.state.value.enabled)
            assertFalse(vm.state.value.canSave)

            runCurrent()
            assertFalse(vm.state.value.saving)
            assertFalse(vm.state.value.enabled)
            assertEquals("", vm.state.value.draft.passwordDraft.password)
        }

    @Test
    fun `the form changes when the user edits the path`() =
        newEntryTest {
            val vm = createViewModel("dev/")
            assertFalse(vm.state.value.changed)

            vm.updatePath("dev/github.com")

            assertTrue(vm.state.value.changed)
        }

    private companion object {
        const val PATH = "dev/github.com"
        const val CARD = "cards/visa"
        val NEW_PATH_FIELD = PathFieldView(error = null, exists = false, hint = "new · creates folder dev/", suggestions = emptyList())
    }
}
