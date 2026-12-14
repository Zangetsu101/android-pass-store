// SPDX-License-Identifier: GPL-3.0-or-later
package com.zangetsu101.pass.browser.detail

import com.zangetsu101.pass.browser.edit.EntryEditorState
import com.zangetsu101.pass.browser.edit.SecretDraft
import com.zangetsu101.pass.browser.platform.EntryUnlocker
import com.zangetsu101.pass.browser.platform.FakeBrowserClock
import com.zangetsu101.pass.browser.platform.FakeSecretClipboard
import com.zangetsu101.pass.browser.platform.SecretCopy
import com.zangetsu101.pass.decryption.Credentials
import com.zangetsu101.pass.decryption.DecryptedEntry
import com.zangetsu101.pass.decryption.DecryptionError
import com.zangetsu101.pass.decryption.EditableEntry
import com.zangetsu101.pass.decryption.EntryEditSource
import com.zangetsu101.pass.decryption.ciphertextDigest
import com.zangetsu101.pass.gitsync.FileCommitInfo
import com.zangetsu101.pass.keymanagement.session.BiometricAuthException
import com.zangetsu101.pass.keymanagement.session.EndReason
import com.zangetsu101.pass.keymanagement.session.SessionError
import com.zangetsu101.pass.keymanagement.session.SessionState
import com.zangetsu101.pass.otp.parseOtp
import com.zangetsu101.pass.passstore.EntryPath
import com.zangetsu101.pass.passstore.EntryType
import com.zangetsu101.pass.passstore.PassEntry
import com.zangetsu101.pass.passstore.PasswordSource
import com.zangetsu101.pass.passstore.SavedEntry
import com.zangetsu101.pass.preferences.AppPreferences
import com.zangetsu101.pass.testing.FakeSessionOperations
import com.zangetsu101.pass.testing.TestPassStore
import com.zangetsu101.pass.testing.testAppPreferences
import com.zangetsu101.pass.testing.testPassStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import java.io.File

@OptIn(ExperimentalCoroutinesApi::class)
class EntryDetailViewModelTest {
    private val testDispatcher = StandardTestDispatcher()

    @TempDir lateinit var tempDir: File

    private lateinit var store: TestPassStore
    private lateinit var preferences: AppPreferences
    private val session = FakeSessionOperations()
    private val clipboard = FakeSecretClipboard()
    private val clock = FakeBrowserClock(elapsed = { testDispatcher.scheduler.currentTime })
    private var unlockCalls = 0

    private var unlockAnswer: suspend (PassEntry) -> DecryptedEntry = { store.decrypt(it) }
    private val unlocker =
        EntryUnlocker { entry ->
            unlockCalls++
            unlockAnswer(entry)
        }

    private val entryWithNoFile = PassEntry("test/secret.gpg", "test", "secret", File("test/secret.gpg"))

    private val fakeCredentials =
        Credentials(
            secret = "p4ssw0rd".toCharArray(),
            notes = "private notes\ncvv: 123",
            username = "user@example.com",
        )

    @BeforeEach
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
    }

    @AfterEach
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun detailTest(body: suspend TestScope.() -> Unit) =
        runTest(testDispatcher) {
            store = testPassStore(tempDir)
            preferences = testAppPreferences(tempDir)
            body()
        }

    private fun createViewModel(entry: PassEntry = entryWithNoFile) =
        EntryDetailViewModel(
            entry = entry,
            clipboard = clipboard,
            clock = clock,
            sessionOperations = session,
            gitSync = store.git,
            appPreferences = preferences,
            entryWriter = store.writer,
        ).apply { onLifecycleChanged(resumed = true) }

    /** Writes [plaintext] to the store and opens the entry decrypted. */
    private suspend fun TestScope.unlocked(
        path: String = LOGIN_PATH,
        plaintext: String = LOGIN,
    ): EntryDetailViewModel {
        val vm = createViewModel(store.write(path, plaintext))
        vm.authenticate(unlocker)
        runCurrent()
        return vm
    }

    private suspend fun TestScope.editing(
        path: String = LOGIN_PATH,
        plaintext: String = LOGIN,
    ) = unlocked(path, plaintext).apply { startEditing() }

    /** Opens the entry, saves [notes] in the editor, and returns to the saved entry. */
    private suspend fun TestScope.saved(
        plaintext: String = LOGIN,
        notes: String,
    ) = editing(plaintext = plaintext).apply {
        updateEditorNotes(notes)
        saveEditor()
        runCurrent()
    }

    private fun TestScope.collectStates(viewModel: EntryDetailViewModel): MutableList<EntryDetailUiState> {
        val states = mutableListOf<EntryDetailUiState>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { viewModel.state.collect { states += it } }
        return states
    }

    private fun givenOtpEntry() {
        val otp = parseOtp("otpauth://totp/test?secret=GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ")
        unlockAnswer = { DecryptedEntry(fakeCredentials.copy(otp = otp)) }
    }

    private suspend fun TestScope.copySecretWithTimeout(timeoutSeconds: Int): EntryDetailViewModel {
        preferences.setClipboardTimeout(timeoutSeconds)
        unlockAnswer = { DecryptedEntry(fakeCredentials) }
        val viewModel = createViewModel()
        runCurrent()
        viewModel.authenticate(unlocker)
        runCurrent()
        viewModel.copySecret()
        return viewModel
    }

    private val EntryDetailViewModel.draft get() = (state.value.mode as EntryDetailMode.EditEntry).draft

    private val EntryDetailViewModel.decrypted get() = state.value.unlockState as UnlockState.Decrypted

    private fun EntryEditorState.passwordDraft() = (secretDraft as SecretDraft.Password).draft

    private val lastCommit: FileCommitInfo get() =
        store.git.commits
            .last()
            .info

    private fun credentials(
        secret: String,
        notes: String,
        username: String = "alice",
    ) = Credentials(secret.toCharArray(), notes, username)

    @Test
    fun `the header name is the file name before decryption and the Username Line after it`() {
        val credentials = fakeCredentials.copy(username = "alice")

        assertEquals("secret", UnlockState.Idle.headerName(entryWithNoFile))
        assertEquals("alice", UnlockState.Decrypted(credentials).headerName(entryWithNoFile))
    }

    @Test
    fun `an OTP copy puts the current code on the clipboard for the clipboard timeout`() =
        detailTest {
            givenOtpEntry()
            preferences.setClipboardTimeout(12)
            // RFC 6238 gives 94287082 for this secret at 59 seconds. The entry uses 6 digits.
            clock.epochSeconds = 59
            val vm = createViewModel()
            vm.authenticate(unlocker)
            runCurrent()

            vm.copyOtp()

            assertEquals(listOf(SecretCopy("otp", "287082", 12_000L)), clipboard.copies)
            assertEquals(Copied.OtpCode, vm.decrypted.copied)
        }

    @Test
    fun `the OTP copied mark clears after a second and a half`() =
        detailTest {
            givenOtpEntry()
            val vm = createViewModel()
            vm.authenticate(unlocker)
            runCurrent()
            vm.copyOtp()

            advanceTimeBy(1_500)
            assertEquals(Copied.OtpCode, vm.decrypted.copied)
            advanceTimeBy(1)
            runCurrent()

            assertEquals(null, vm.decrypted.copied)
        }

    @Test
    fun `an OTP copy does not extend the entry lock`() =
        detailTest {
            givenOtpEntry()
            val vm = createViewModel()
            vm.authenticate(unlocker)
            runCurrent()
            advanceTimeBy(50_000)
            vm.copyOtp()

            advanceTimeBy(10_000)
            runCurrent()
            vm.copyOtp()

            assertEquals(UnlockState.Idle, vm.state.value.unlockState)
            assertEquals(1, clipboard.copies.size)
        }

    @Test
    fun `a confirmed delete removes the entry file`() =
        detailTest {
            val vm = unlocked()
            vm.requestDelete()

            vm.confirmDelete()
            runCurrent()

            assertEquals(EntryDeletion.Deleted, vm.state.value.deletion)
            assertFalse(store.exists(LOGIN_PATH))
            assertEquals(listOf("Remove example.com/alice from store."), store.git.messages)
        }

    @Test
    fun `confirmation cannot delete after the session ends`() =
        detailTest {
            val vm = createViewModel(store.write(LOGIN_PATH, LOGIN))
            vm.requestDelete()
            assertEquals(EntryDeletion.Idle, vm.state.value.deletion)
            vm.authenticate(unlocker)
            runCurrent()
            vm.requestDelete()
            assertEquals(EntryDeletion.Confirming, vm.state.value.deletion)

            session.endSession(EndReason.TIMEOUT)
            vm.confirmDelete()
            runCurrent()

            assertEquals(EntryDeletion.Idle, vm.state.value.deletion)
            assertTrue(store.exists(LOGIN_PATH))
            assertEquals(emptyList<String>(), store.git.messages)
        }

    @Test
    fun `an open draft can be saved after the session expires`() =
        detailTest {
            val vm = editing()
            vm.updateEditorPassword("new password\t")
            session.endSession(EndReason.TIMEOUT)
            runCurrent()
            assertEquals("newpassword", vm.draft.secret)

            vm.saveEditor()
            runCurrent()

            assertEquals("newpassword\nnotes", store.read(LOGIN_PATH))
            assertEquals(listOf("Edit password for example.com/alice using editor."), store.git.messages)
            assertEquals(EntryDetailMode.ViewEntry, vm.state.value.mode)
            assertEquals(UnlockState.Decrypted(credentials("newpassword", "notes"), canEdit = false), vm.state.value.unlockState)
            assertEquals(GitStatus.Tracked(lastCommit), vm.state.value.gitStatus)
        }

    @Test
    fun `an entry saved after the session expires cannot be edited and locks at its deadline`() =
        detailTest {
            val vm = editing()
            vm.updateEditorPassword("newpassword")
            session.endSession(EndReason.TIMEOUT)
            vm.saveEditor()
            runCurrent()

            vm.startEditing()
            assertEquals(EntryDetailMode.ViewEntry, vm.state.value.mode)
            advanceTimeBy(60_000)
            runCurrent()

            assertEquals(UnlockState.Idle, vm.state.value.unlockState)
        }

    @Test
    fun `a save after a manual session end locks the saved entry`() =
        detailTest {
            val vm = editing()
            vm.updateEditorPassword("newpassword")
            vm.saveEditor()
            session.endSession(EndReason.MANUAL)
            runCurrent()

            assertEquals("newpassword\nnotes", store.read(LOGIN_PATH))
            assertEquals(UnlockState.Idle, vm.state.value.unlockState)
            assertEquals(EntryDetailMode.ViewEntry, vm.state.value.mode)
            assertEquals(GitStatus.Tracked(lastCommit), vm.state.value.gitStatus)
        }

    @Test
    fun `a save that finds the entry changed on disk keeps the draft and shows the error`() =
        detailTest {
            val vm = editing()
            store.write(LOGIN_PATH, "changed elsewhere\nnotes")
            vm.updateEditorPassword("newpassword")

            vm.saveEditor()
            runCurrent()

            assertEquals("entry changed on disk · reopen it to edit", vm.draft.error)
            assertEquals("changed elsewhere\nnotes", store.read(LOGIN_PATH))
        }

    @Test
    fun `a regenerate in the editor saves with the generated source until the user types`() =
        detailTest {
            val vm = editing()

            val settings = vm.draft.passwordDraft().settings
            vm.updateEditorGenerator(settings.withLength(32))
            val generated = vm.draft.secret
            assertEquals(32, generated.length)
            assertTrue(vm.draft.passwordDraft().generated)
            assertEquals(PasswordSource.Generated, vm.draft.plan.passwordSource)

            vm.updateEditorPassword(generated + "x")
            assertFalse(vm.draft.passwordDraft().generated)
            assertEquals(PasswordSource.Given, vm.draft.plan.passwordSource)

            vm.regenerateEditorPassword()
            vm.updateEditorNotes("new notes")
            assertEquals(PasswordSource.Given, vm.draft.plan.passwordSource)
            vm.updateEditorNotes("notes")
            val regenerated = vm.draft.secret
            assertEquals(32, regenerated.length)
            vm.saveEditor()
            runCurrent()

            assertEquals("$regenerated\nnotes", store.read(LOGIN_PATH))
            assertEquals(listOf("Replace generated password for example.com/alice."), store.git.messages)
        }

    @Test
    fun `the editor requires a password when the original login has one`() =
        detailTest {
            val vm = editing(plaintext = "password")
            assertFalse(vm.draft.changed)

            vm.updateEditorPassword("  \t")
            vm.saveEditor()
            runCurrent()

            assertEquals("password cannot be empty", vm.draft.error)
            assertEquals("password", store.read(LOGIN_PATH))
            vm.discardEditor()
            assertEquals(EntryDetailMode.ViewEntry, vm.state.value.mode)
        }

    @Test
    fun `an OTP-only Entry can save notes with an empty password`() =
        detailTest {
            val vm = editing(plaintext = "otpauth://invalid")

            vm.updateEditorNotes("new notes")
            vm.saveEditor()
            runCurrent()

            assertEquals("otpauth://invalid\nnew notes", store.read(LOGIN_PATH))
            assertEquals(credentials("", "new notes"), vm.decrypted.credentials.copy(otp = null))
            assertEquals(EntryDetailMode.ViewEntry, vm.state.value.mode)
        }

    @Test
    fun `a saved OTP-only Entry opens again unchanged with its OTP Line`() =
        detailTest {
            val vm = saved(plaintext = "otpauth://invalid", notes = "new notes")

            vm.startEditing()

            assertEquals("new notes", vm.draft.notes)
            assertTrue(vm.draft.hasOtp)
            assertFalse(vm.draft.changed)
        }

    @Test
    fun `a saved entry still locks when the session ends later`() =
        detailTest {
            val vm = saved(notes = "new notes")

            session.endSession(EndReason.TIMEOUT)
            runCurrent()

            assertEquals(UnlockState.Failed("session ended — unlock again"), vm.state.value.unlockState)
        }

    @Test
    fun `an unchanged card number is written back exactly as it was`() =
        detailTest {
            val vm = editing(CARD_PATH, "4111 1111 1111 1111\ncvv: 123")
            assertEquals(EntryType.Card, vm.draft.type)
            assertEquals("4111111111111111", vm.draft.secret)

            vm.updateEditorCardNumber("4111-1111-1111-1111")
            assertFalse(vm.draft.changed)
            vm.updateEditorNotes("cvv: 456")
            vm.saveEditor()
            runCurrent()

            assertEquals("4111 1111 1111 1111\ncvv: 456", store.read(CARD_PATH))
        }

    @Test
    fun `a changed card number is saved as digits only`() =
        detailTest {
            val vm = editing(CARD_PATH, "4111 1111 1111 1111\ncvv: 123")

            vm.updateEditorCardNumber("4242 4242-4242 4242")
            assertTrue(vm.draft.changed)
            vm.saveEditor()
            runCurrent()

            assertEquals("4242424242424242\ncvv: 123", store.read(CARD_PATH))
        }

    @Test
    fun `the card editor requires a card number`() =
        detailTest {
            val vm = editing(CARD_PATH, "4111111111111111")

            vm.updateEditorCardNumber("")
            vm.saveEditor()
            runCurrent()

            assertEquals("card number cannot be empty", vm.draft.error)
            assertEquals("4111111111111111", store.read(CARD_PATH))
        }

    @Test
    fun `the password generator does not change a card number`() =
        detailTest {
            val vm = editing(CARD_PATH, "4111111111111111")

            vm.regenerateEditorPassword()
            vm.updateEditorPassword("hunter2")

            assertEquals("4111111111111111", vm.draft.secret)
            assertFalse(vm.draft.changed)
        }

    @Test
    fun `a copied card number has the card number label`() =
        detailTest {
            val vm = unlocked(CARD_PATH, "4111111111111111")

            vm.copySecret()

            assertEquals(listOf(SecretCopy("card number", "4111111111111111", 45_000L)), clipboard.copies)
        }

    @Test
    fun `a paused screen hides the details and a resume before the deadline shows them again`() =
        detailTest {
            var elapsed = 0L
            clock.elapsed = { elapsed }
            unlockAnswer = { DecryptedEntry(fakeCredentials) }
            val viewModel = createViewModel()
            viewModel.authenticate(unlocker)
            runCurrent()
            viewModel.toggleReveal()

            viewModel.onLifecycleChanged(resumed = false)
            assertEquals(UnlockState.Idle, viewModel.state.value.unlockState)
            assertFalse(viewModel.state.value.resumed)

            elapsed = 59_999L
            viewModel.onLifecycleChanged(resumed = true)
            assertEquals(UnlockState.Decrypted(fakeCredentials, secretRevealed = true), viewModel.state.value.unlockState)
            assertEquals(1, unlockCalls)
        }

    @Test
    fun `a resume after the deadline in deep sleep never shows the details`() =
        detailTest {
            var elapsed = 0L
            clock.elapsed = { elapsed }
            unlockAnswer = { DecryptedEntry(fakeCredentials) }
            val viewModel = createViewModel()
            val states = collectStates(viewModel)
            viewModel.authenticate(unlocker)
            runCurrent()
            viewModel.onLifecycleChanged(resumed = false)
            states.clear()

            elapsed = 60_000L
            viewModel.onLifecycleChanged(resumed = true)

            assertEquals(listOf(true), states.map { it.resumed })
            assertEquals(listOf<UnlockState>(UnlockState.Idle), states.map { it.unlockState })
        }

    @Test
    fun `details that decrypt while the screen is paused show only after a resume`() =
        detailTest {
            unlockAnswer = { DecryptedEntry(fakeCredentials) }
            val viewModel = createViewModel()
            viewModel.authenticate(unlocker)
            viewModel.onLifecycleChanged(resumed = false)
            runCurrent()
            assertEquals(UnlockState.Idle, viewModel.state.value.unlockState)

            viewModel.onLifecycleChanged(resumed = true)
            assertEquals(UnlockState.Decrypted(fakeCredentials), viewModel.state.value.unlockState)
        }

    @Test
    fun `a paused screen still locks when the session ends`() =
        detailTest {
            unlockAnswer = { DecryptedEntry(fakeCredentials) }
            val viewModel = createViewModel()
            viewModel.authenticate(unlocker)
            runCurrent()
            viewModel.onLifecycleChanged(resumed = false)

            session.endSession(EndReason.MANUAL)
            runCurrent()
            viewModel.onLifecycleChanged(resumed = true)

            assertEquals(UnlockState.Failed("session ended — unlock again"), viewModel.state.value.unlockState)
        }

    @Test
    fun `configuration recreation preserves details and original deadline`() =
        detailTest {
            unlockAnswer = { DecryptedEntry(fakeCredentials) }
            val viewModel = createViewModel()
            viewModel.onScreenEntered(unlocker)
            runCurrent()
            viewModel.toggleReveal()
            advanceTimeBy(50_000)
            viewModel.onLifecycleChanged(resumed = false)
            viewModel.onScreenDisposed(changingConfigurations = true)
            viewModel.onLifecycleChanged(resumed = true)
            viewModel.onScreenEntered(unlocker)
            runCurrent()
            assertEquals(UnlockState.Decrypted(fakeCredentials, secretRevealed = true), viewModel.state.value.unlockState)
            advanceTimeBy(10_000)
            runCurrent()
            assertEquals(UnlockState.Idle, viewModel.state.value.unlockState)
            assertEquals(1, unlockCalls)
        }

    @Test
    fun `recreation after original deadline stays locked until explicit decrypt`() =
        detailTest {
            var elapsed = 0L
            clock.elapsed = { elapsed }
            unlockAnswer = { DecryptedEntry(fakeCredentials) }
            val viewModel = createViewModel()
            viewModel.onScreenEntered(unlocker)
            runCurrent()
            viewModel.onLifecycleChanged(resumed = false)
            viewModel.onScreenDisposed(changingConfigurations = true)
            elapsed = 65_000L
            viewModel.onLifecycleChanged(resumed = true)
            viewModel.onScreenEntered(unlocker)
            runCurrent()
            assertEquals(UnlockState.Idle, viewModel.state.value.unlockState)
            assertEquals(1, unlockCalls)

            viewModel.authenticate(unlocker)
            runCurrent()
            assertEquals(UnlockState.Decrypted(fakeCredentials), viewModel.state.value.unlockState)
            assertEquals(2, unlockCalls)
        }

    @Test
    fun `navigation disposal still locks immediately without automatic reauthentication`() =
        detailTest {
            unlockAnswer = { DecryptedEntry(fakeCredentials) }
            val viewModel = createViewModel()
            viewModel.onScreenEntered(unlocker)
            runCurrent()
            viewModel.onScreenDisposed(changingConfigurations = false)
            assertEquals(UnlockState.Idle, viewModel.state.value.unlockState)
            viewModel.onScreenEntered(unlocker)
            runCurrent()
            assertEquals(UnlockState.Idle, viewModel.state.value.unlockState)
            assertEquals(1, unlockCalls)
        }

    @Test
    fun `recreation during decryption keeps the original operation`() =
        detailTest {
            unlockAnswer = {
                delay(1_000)
                DecryptedEntry(fakeCredentials)
            }
            val viewModel = createViewModel()
            viewModel.onScreenEntered(unlocker)
            runCurrent()
            viewModel.onScreenDisposed(changingConfigurations = true)
            viewModel.onScreenEntered(unlocker)
            advanceTimeBy(1_000)
            runCurrent()
            assertEquals(UnlockState.Decrypted(fakeCredentials), viewModel.state.value.unlockState)
            assertEquals(1, unlockCalls)
        }

    @Test
    fun `entry locks sixty seconds after decryption without ending session`() =
        detailTest {
            unlockAnswer = { DecryptedEntry(fakeCredentials) }
            val viewModel = createViewModel()
            viewModel.authenticate(unlocker)
            runCurrent()
            advanceTimeBy(59_999)
            assertEquals(UnlockState.Decrypted(fakeCredentials), viewModel.state.value.unlockState)
            advanceTimeBy(1)
            runCurrent()
            assertEquals(UnlockState.Idle, viewModel.state.value.unlockState)
            assertEquals(SessionState.Active, session.sessionState.value)
        }

    @Test
    fun `reveal and copy never extend the original deadline`() =
        detailTest {
            unlockAnswer = { DecryptedEntry(fakeCredentials) }
            val viewModel = createViewModel()
            viewModel.authenticate(unlocker)
            runCurrent()
            advanceTimeBy(50_000)
            viewModel.toggleReveal()
            viewModel.copySecret()
            advanceTimeBy(10_000)
            runCurrent()
            assertEquals(UnlockState.Idle, viewModel.state.value.unlockState)
        }

    @Test
    fun `return before deadline retains details but return after sleep locks synchronously`() =
        detailTest {
            var elapsed = 0L
            clock.elapsed = { elapsed }
            unlockAnswer = { DecryptedEntry(fakeCredentials) }
            val viewModel = createViewModel()
            viewModel.authenticate(unlocker)
            runCurrent()
            elapsed = 50_000L
            viewModel.onLifecycleChanged(resumed = false)
            viewModel.onLifecycleChanged(resumed = true)
            assertEquals(UnlockState.Decrypted(fakeCredentials), viewModel.state.value.unlockState)
            elapsed = 60_000L
            viewModel.onLifecycleChanged(resumed = false)
            viewModel.onLifecycleChanged(resumed = true)
            assertEquals(UnlockState.Idle, viewModel.state.value.unlockState)
        }

    @Test
    fun `expired details cannot be revealed or copied before timer resumes`() =
        detailTest {
            unlockAnswer = { DecryptedEntry(fakeCredentials) }
            val viewModel = createViewModel()
            viewModel.authenticate(unlocker)
            runCurrent()
            clock.elapsed = { 60_000L }
            viewModel.copySecret()
            viewModel.toggleReveal()
            assertEquals(UnlockState.Idle, viewModel.state.value.unlockState)
            assertTrue(clipboard.copies.isEmpty())
        }

    @Test
    fun `navigation locks immediately and a subsequent decrypt gets a new deadline`() =
        detailTest {
            unlockAnswer = { DecryptedEntry(fakeCredentials) }
            val viewModel = createViewModel()
            viewModel.authenticate(unlocker)
            runCurrent()
            advanceTimeBy(10_000)
            viewModel.lock()
            assertEquals(UnlockState.Idle, viewModel.state.value.unlockState)
            viewModel.authenticate(unlocker)
            runCurrent()
            advanceTimeBy(50_000)
            runCurrent()
            assertEquals(UnlockState.Decrypted(fakeCredentials), viewModel.state.value.unlockState)
            advanceTimeBy(10_000)
            runCurrent()
            assertEquals(UnlockState.Idle, viewModel.state.value.unlockState)
        }

    @Test
    fun `navigation during decryption cannot repopulate details`() =
        detailTest {
            unlockAnswer = {
                withContext(NonCancellable) {
                    delay(1_000)
                    DecryptedEntry(fakeCredentials)
                }
            }
            val viewModel = createViewModel()
            viewModel.authenticate(unlocker)
            runCurrent()
            viewModel.lock()
            advanceTimeBy(1_000)
            runCurrent()
            assertEquals(UnlockState.Idle, viewModel.state.value.unlockState)
        }

    @Test
    fun `deadline starts on successful decryption not authentication start`() =
        detailTest {
            unlockAnswer = {
                delay(10_000)
                DecryptedEntry(fakeCredentials)
            }
            val viewModel = createViewModel()
            viewModel.authenticate(unlocker)
            runCurrent()
            advanceTimeBy(10_000)
            runCurrent()
            advanceTimeBy(59_999)
            assertEquals(UnlockState.Decrypted(fakeCredentials), viewModel.state.value.unlockState)
            advanceTimeBy(1)
            runCurrent()
            assertEquals(UnlockState.Idle, viewModel.state.value.unlockState)
        }

    @Test
    fun `the git status shows the last commit of the entry`() =
        detailTest {
            store.writer.insert(EntryPath("example.com/alice"), null, "password", "", PasswordSource.Given)
            val viewModel = createViewModel(checkNotNull(store.passStore.readEntry(LOGIN_PATH)))

            runCurrent()

            assertEquals(GitStatus.Tracked(lastCommit), viewModel.state.value.gitStatus)
        }

    @Test
    fun `an entry with no commit shows as untracked`() =
        detailTest {
            val viewModel = createViewModel()

            runCurrent()

            assertEquals(GitStatus.Untracked, viewModel.state.value.gitStatus)
        }

    @Test
    fun `a second unlock while the entry decrypts does nothing`() =
        detailTest {
            unlockAnswer = { DecryptedEntry(fakeCredentials) }
            val viewModel = createViewModel()
            runCurrent()

            viewModel.authenticate(unlocker)
            assertEquals(UnlockState.Decrypting, viewModel.state.value.unlockState)

            viewModel.authenticate(unlocker)
            runCurrent()

            assertEquals(1, unlockCalls)
        }

    @Test
    fun `a successful unlock shows the details`() =
        detailTest {
            unlockAnswer = { DecryptedEntry(fakeCredentials) }
            val viewModel = createViewModel()
            runCurrent()

            viewModel.authenticate(unlocker)
            runCurrent()

            assertEquals(UnlockState.Decrypted(fakeCredentials), viewModel.state.value.unlockState)
        }

    @Test
    fun `a cancelled biometric prompt keeps the entry locked`() =
        detailTest {
            unlockAnswer = { throw BiometricAuthException("cancelled") }
            val viewModel = createViewModel()
            runCurrent()

            viewModel.authenticate(unlocker)
            runCurrent()

            assertEquals(UnlockState.Idle, viewModel.state.value.unlockState)
        }

    @Test
    fun `an unlock without an active session tells the user to unlock from home`() =
        detailTest {
            unlockAnswer = { throw SessionError.NoActiveSession() }
            val viewModel = createViewModel()
            runCurrent()

            viewModel.authenticate(unlocker)
            runCurrent()

            assertEquals(
                UnlockState.Failed("session expired — return to home and unlock"),
                viewModel.state.value.unlockState,
            )
        }

    @Test
    fun `a decryption error shows its message`() =
        detailTest {
            unlockAnswer = { throw DecryptionError("Bad key") }
            val viewModel = createViewModel()
            runCurrent()

            viewModel.authenticate(unlocker)
            runCurrent()

            assertEquals(UnlockState.Failed("Bad key"), viewModel.state.value.unlockState)
        }

    @Test
    fun `a tap on the password shows it and a second tap hides it`() =
        detailTest {
            unlockAnswer = { DecryptedEntry(fakeCredentials) }
            val viewModel = createViewModel()
            runCurrent()
            viewModel.authenticate(unlocker)
            runCurrent()

            assertFalse(viewModel.decrypted.secretRevealed)

            viewModel.toggleReveal()
            assertTrue(viewModel.decrypted.secretRevealed)

            viewModel.toggleReveal()
            assertFalse(viewModel.decrypted.secretRevealed)
        }

    @Test
    fun `the clipboard timeout does not depend on the entry lock`() =
        detailTest {
            val viewModel = copySecretWithTimeout(90)
            assertEquals(Copied.Secret, viewModel.decrypted.copied)

            advanceTimeBy(90_001)
            runCurrent()

            assertEquals(UnlockState.Idle, viewModel.state.value.unlockState)
            assertEquals(listOf(SecretCopy("password", "p4ssw0rd", 90_000L)), clipboard.copies)
        }

    @ParameterizedTest(name = "{0} s timeout, {1} ms later")
    @CsvSource("10, 9999", "30, 29999")
    fun `the copied mark stays until the clipboard timeout ends`(
        timeoutSeconds: Int,
        elapsedMillis: Long,
    ) = detailTest {
        val viewModel = copySecretWithTimeout(timeoutSeconds)

        advanceTimeBy(elapsedMillis)
        runCurrent()

        assertEquals(Copied.Secret, viewModel.decrypted.copied)
    }

    @ParameterizedTest(name = "{0} s timeout, {1} ms later")
    @CsvSource("10, 10000", "10, 10001", "30, 30000", "30, 30001")
    fun `the copied mark clears when the clipboard timeout ends`(
        timeoutSeconds: Int,
        elapsedMillis: Long,
    ) = detailTest {
        val viewModel = copySecretWithTimeout(timeoutSeconds)

        advanceTimeBy(elapsedMillis)
        runCurrent()

        assertEquals(null, viewModel.decrypted.copied)
    }

    @Test
    fun `a field copy is sensitive and takes the copied mark`() =
        detailTest {
            preferences.setClipboardTimeout(12)
            val credentials = fakeCredentials.copy(notes = "note\nusername: alice\npin: 4821")
            unlockAnswer = { DecryptedEntry(credentials) }
            val viewModel = createViewModel()
            runCurrent()
            viewModel.authenticate(unlocker)
            runCurrent()
            viewModel.copySecret()

            viewModel.copyField(1)

            assertEquals(
                listOf(SecretCopy("password", "p4ssw0rd", 12_000L), SecretCopy("pin", "4821", 12_000L)),
                clipboard.copies,
            )
            assertEquals(Copied.Field(1), viewModel.decrypted.copied)

            viewModel.copySecret()
            assertEquals(Copied.Secret, viewModel.decrypted.copied)

            viewModel.copyField(0)
            advanceTimeBy(12_001)
            runCurrent()
            assertEquals(null, viewModel.decrypted.copied)
        }

    @Test
    fun `the end of the OTP hint keeps a later copied mark`() =
        detailTest {
            givenOtpEntry()
            val viewModel = createViewModel()
            runCurrent()
            viewModel.authenticate(unlocker)
            runCurrent()

            viewModel.copyOtp()
            viewModel.copySecret()
            advanceTimeBy(1501)
            runCurrent()

            assertEquals(Copied.Secret, viewModel.decrypted.copied)
        }

    @Test
    fun `a tap on a secret field shows its value and a second tap blurs it again`() =
        detailTest {
            val credentials = fakeCredentials.copy(notes = "username: alice\npin: 4821\ncvv: 123")
            unlockAnswer = { DecryptedEntry(credentials) }
            val viewModel = createViewModel()
            runCurrent()
            viewModel.authenticate(unlocker)
            runCurrent()

            viewModel.toggleFieldReveal(1)
            viewModel.toggleFieldReveal(2)
            assertEquals(setOf(1, 2), viewModel.decrypted.revealedFields)

            viewModel.toggleFieldReveal(1)
            assertEquals(setOf(2), viewModel.decrypted.revealedFields)
        }

    private suspend fun TestScope.savedByAddOtp(): Pair<PassEntry, SavedEntry> {
        val entry = store.write(LOGIN_PATH, LOGIN)
        val source = EntryEditSource(EditableEntry(LOGIN), entry.encryptedFile.readBytes().ciphertextDigest())
        val saved = store.writer.addOtp(entry, source, OTP_LINK)
        runCurrent()
        return entry to saved
    }

    @Test
    fun `an entry that another screen saved shows at once and needs no decrypt`() =
        detailTest {
            val (entry, saved) = savedByAddOtp()
            val viewModel = createViewModel(entry)

            viewModel.showSavedEntry(saved)
            viewModel.onScreenEntered(unlocker)
            runCurrent()

            assertEquals(0, unlockCalls)
            assertEquals(
                "Example · alice",
                viewModel.decrypted.credentials.otp
                    ?.label
                    ?.name,
            )
            assertEquals(GitStatus.Tracked(saved.commit), viewModel.state.value.gitStatus)
        }

    @Test
    fun `a saved entry does not replace an entry that the screen already decrypts`() =
        detailTest {
            val (entry, saved) = savedByAddOtp()
            store.write(LOGIN_PATH, "disk password\n")
            val viewModel = createViewModel(entry)
            viewModel.onScreenEntered(unlocker)
            runCurrent()

            viewModel.showSavedEntry(saved)

            assertEquals(1, unlockCalls)
            assertEquals("disk password", String(viewModel.decrypted.credentials.secret))
            assertEquals(null, viewModel.decrypted.credentials.otp)
        }

    private companion object {
        const val LOGIN_PATH = "example.com/alice.gpg"
        const val LOGIN = "old password\nnotes"
        const val CARD_PATH = "cards/visa.gpg"
        const val OTP_LINK = "otpauth://totp/Example:alice?secret=JBSWY3DPEHPK3PXP"
    }
}
