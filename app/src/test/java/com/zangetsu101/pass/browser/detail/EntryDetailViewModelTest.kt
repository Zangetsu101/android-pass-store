// SPDX-License-Identifier: GPL-3.0-or-later
package com.zangetsu101.pass.browser.detail

import com.zangetsu101.pass.browser.edit.EntryEditorState
import com.zangetsu101.pass.browser.edit.SecretDraft
import com.zangetsu101.pass.browser.platform.EntryUnlocker
import com.zangetsu101.pass.browser.platform.FakeBrowserClock
import com.zangetsu101.pass.browser.platform.FakeSecretClipboard
import com.zangetsu101.pass.browser.platform.SecretCopy
import com.zangetsu101.pass.browser.unlock.Copied
import com.zangetsu101.pass.browser.unlock.UnlockState
import com.zangetsu101.pass.decryption.Credentials
import com.zangetsu101.pass.decryption.DecryptedEntry
import com.zangetsu101.pass.decryption.RawEntry
import com.zangetsu101.pass.gitsync.FileCommitInfo
import com.zangetsu101.pass.keymanagement.session.EndReason
import com.zangetsu101.pass.keymanagement.session.SessionError
import com.zangetsu101.pass.otp.parseOtp
import com.zangetsu101.pass.passstore.EntryPath
import com.zangetsu101.pass.passstore.EntryType
import com.zangetsu101.pass.passstore.PassEntry
import com.zangetsu101.pass.passstore.PasswordSource
import com.zangetsu101.pass.preferences.AppPreferences
import com.zangetsu101.pass.testing.FakeSessionOperations
import com.zangetsu101.pass.testing.TestPassStore
import com.zangetsu101.pass.testing.testAppPreferences
import com.zangetsu101.pass.testing.testPassStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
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
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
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

    private fun fakeDecrypted(credentials: Credentials = fakeCredentials) =
        DecryptedEntry(credentials, RawEntry("p4ssw0rd\nprivate notes\ncvv: 123", byteArrayOf(1, 2, 3)))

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

    private fun TestScope.createViewModel(entry: PassEntry = entryWithNoFile) =
        EntryDetailViewModel(
            entry = entry,
            clipboard = clipboard,
            clock = clock,
            sessionOperations = session,
            gitSync = store.git,
            appPreferences = preferences,
            entryWriter = store.writer,
        ).apply {
            onLifecycleChanged(resumed = true)
            runCurrent()
        }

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
    ) = unlocked(path, plaintext).apply {
        startEditing()
        runCurrent()
    }

    private suspend fun TestScope.saved(
        plaintext: String = LOGIN,
        notes: String,
    ) = editing(plaintext = plaintext).apply {
        updateEditorNotes(notes)
        runCurrent()
        saveEditor(unlocker)
        runCurrent()
    }

    private fun givenOtpEntry() {
        val otp = parseOtp("otpauth://totp/test?secret=GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ")
        unlockAnswer = { fakeDecrypted(fakeCredentials.copy(otp = otp)) }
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
        assertEquals("alice", UnlockState.Decrypted(entryWithNoFile.path, credentials).headerName(entryWithNoFile))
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
            runCurrent()

            assertEquals(listOf(SecretCopy("otp", "287082", 12_000L)), clipboard.copies)
            assertTrue(vm.state.value.otpCopied)
        }

    @Test
    fun `the OTP copied mark clears after a second and a half`() =
        detailTest {
            givenOtpEntry()
            val vm = createViewModel()
            vm.authenticate(unlocker)
            runCurrent()
            vm.copyOtp()
            runCurrent()

            advanceTimeBy(1_500)
            assertTrue(vm.state.value.otpCopied)
            advanceTimeBy(1)
            runCurrent()

            assertFalse(vm.state.value.otpCopied)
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
            runCurrent()

            assertEquals(UnlockState.Idle, vm.state.value.unlockState)
            assertEquals(1, clipboard.copies.size)
        }

    @Test
    fun `copying secret or field clears the OTP copied mark immediately and copying OTP clears the secret mark`() =
        detailTest {
            givenOtpEntry()
            val vm = createViewModel()
            vm.authenticate(unlocker)
            runCurrent()

            vm.copyOtp()
            assertTrue(vm.state.value.otpCopied)
            vm.copySecret()
            assertFalse(vm.state.value.otpCopied)
            assertEquals(Copied.Secret, vm.decrypted.copied)
            advanceTimeBy(1501)
            runCurrent()
            assertEquals(Copied.Secret, vm.decrypted.copied)

            vm.copyOtp()
            assertTrue(vm.state.value.otpCopied)
            assertNull(vm.decrypted.copied)

            vm.lock()
            vm.authenticate(unlocker)
            runCurrent()
            assertFalse(vm.state.value.otpCopied)

            vm.copyOtp()
            vm.copyField(0)
            assertFalse(vm.state.value.otpCopied)
            assertEquals(Copied.Field(0), vm.decrypted.copied)
        }

    @Test
    fun `collecting state emits local and unlock updates without leaking a decrypted entry after deep sleep`() =
        detailTest {
            var elapsed = 0L
            clock.elapsed = { elapsed }
            unlockAnswer = { fakeDecrypted() }
            val vm = createViewModel()
            val states = mutableListOf<EntryDetailUiState>()
            backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.state.collect { states += it } }

            vm.authenticate(unlocker)
            runCurrent()
            vm.onLifecycleChanged(resumed = false)
            states.clear()

            elapsed = 60_000L
            vm.onLifecycleChanged(resumed = true)

            assertEquals(listOf(true), states.map { it.resumed })
            assertEquals(listOf<UnlockState>(UnlockState.Idle), states.map { it.unlockState })
        }

    @Test
    fun `pausing hides delete confirmation and OTP copied state until resume before the deadline`() =
        detailTest {
            var elapsed = 0L
            clock.elapsed = { elapsed }
            givenOtpEntry()
            val vm = createViewModel()
            vm.authenticate(unlocker)
            runCurrent()

            vm.copyOtp()
            vm.requestDelete()
            assertTrue(vm.state.value.otpCopied)
            assertEquals(EntryDeletion.Confirming, vm.state.value.deletion)

            vm.onLifecycleChanged(resumed = false)
            assertFalse(vm.state.value.otpCopied)
            assertEquals(EntryDeletion.Idle, vm.state.value.deletion)

            elapsed = 1_000L
            vm.onLifecycleChanged(resumed = true)
            assertTrue(vm.state.value.otpCopied)
            assertEquals(EntryDeletion.Confirming, vm.state.value.deletion)
        }

    @Test
    fun `copyEditorPassword copies non-empty draft secret with configured timeout`() =
        detailTest {
            preferences.setClipboardTimeout(15)
            val vm = editing()
            vm.updateEditorPassword("draft-secret")

            vm.copyEditorPassword()
            assertEquals(listOf(SecretCopy("password", "draft-secret", 15_000L)), clipboard.copies)

            vm.updateEditorPassword("")
            vm.copyEditorPassword()
            assertEquals(1, clipboard.copies.size)
        }

    @Test
    fun `a confirmed delete removes the entry file`() =
        detailTest {
            val vm = unlocked()
            vm.requestDelete()
            runCurrent()

            vm.confirmDelete()
            runCurrent()

            assertEquals(EntryDeletion.Deleted, vm.state.value.deletion)
            assertFalse(store.exists(LOGIN_PATH))
            assertEquals(listOf("Remove example.com/alice from store."), store.git.messages)
        }

    @Test
    fun `a lock closes the delete confirmation dialog and prevents deletion`() =
        detailTest {
            val vm = createViewModel(store.write(LOGIN_PATH, LOGIN))
            vm.requestDelete()
            runCurrent()
            assertEquals(EntryDeletion.Idle, vm.state.value.deletion)
            vm.authenticate(unlocker)
            runCurrent()
            vm.requestDelete()
            runCurrent()
            assertEquals(EntryDeletion.Confirming, vm.state.value.deletion)

            session.endSession(EndReason.TIMEOUT)
            runCurrent()
            assertEquals(EntryDeletion.Idle, vm.state.value.deletion)

            vm.confirmDelete()
            runCurrent()

            assertEquals(EntryDeletion.Idle, vm.state.value.deletion)
            assertTrue(store.exists(LOGIN_PATH))
            assertEquals(emptyList<String>(), store.git.messages)

            session.createSession("testpass")
            vm.authenticate(unlocker)
            runCurrent()
            assertEquals(EntryDeletion.Idle, vm.state.value.deletion)
        }

    @Test
    fun `saving an edit writes the entry and decrypts it again`() =
        detailTest {
            val vm = editing()
            vm.updateEditorPassword("new password\t")
            runCurrent()
            assertEquals("newpassword", vm.draft.secret)

            vm.saveEditor(unlocker)
            runCurrent()

            assertEquals(2, unlockCalls)
            assertEquals("newpassword\nnotes", store.read(LOGIN_PATH))
            assertEquals(listOf("Edit password for example.com/alice using editor."), store.git.messages)
            assertEquals(EntryDetailMode.ViewEntry, vm.state.value.mode)
            assertEquals(UnlockState.Decrypted(LOGIN_PATH, credentials("newpassword", "notes")), vm.state.value.unlockState)
            assertEquals(GitStatus.Tracked(lastCommit), vm.state.value.gitStatus)
        }

    @Test
    fun `saving an open draft after the session ends writes the entry and asks for a session`() =
        detailTest {
            val vm = editing()
            vm.updateEditorPassword("newpassword")
            runCurrent()
            session.endSession(EndReason.TIMEOUT)
            runCurrent()
            unlockAnswer = { throw SessionError.NoActiveSession() }

            vm.saveEditor(unlocker)
            runCurrent()

            assertEquals("newpassword\nnotes", store.read(LOGIN_PATH))
            assertEquals(EntryDetailMode.ViewEntry, vm.state.value.mode)
            assertEquals(UnlockState.NeedsSession, vm.state.value.unlockState)
            assertEquals(GitStatus.Tracked(lastCommit), vm.state.value.gitStatus)
        }

    @Test
    fun `a save that finds the entry changed on disk keeps the draft and shows the error`() =
        detailTest {
            val vm = editing()
            store.write(LOGIN_PATH, "changed elsewhere\nnotes")
            vm.updateEditorPassword("newpassword")
            runCurrent()

            vm.saveEditor(unlocker)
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
            runCurrent()
            val generated = vm.draft.secret
            assertEquals(32, generated.length)
            assertTrue(vm.draft.passwordDraft().generated)
            assertEquals(PasswordSource.Generated, vm.draft.plan.passwordSource)

            vm.updateEditorPassword(generated + "x")
            runCurrent()
            assertFalse(vm.draft.passwordDraft().generated)
            assertEquals(PasswordSource.Given, vm.draft.plan.passwordSource)

            vm.regenerateEditorPassword()
            vm.updateEditorNotes("new notes")
            runCurrent()
            assertEquals(PasswordSource.Given, vm.draft.plan.passwordSource)
            vm.updateEditorNotes("notes")
            runCurrent()
            val regenerated = vm.draft.secret
            assertEquals(32, regenerated.length)
            vm.saveEditor(unlocker)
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
            runCurrent()
            vm.saveEditor(unlocker)
            runCurrent()

            assertEquals("password cannot be empty", vm.draft.error)
            assertEquals("password", store.read(LOGIN_PATH))
            vm.discardEditor()
            runCurrent()
            assertEquals(EntryDetailMode.ViewEntry, vm.state.value.mode)
        }

    @Test
    fun `an OTP-only Entry can save notes with an empty password`() =
        detailTest {
            val vm = editing(plaintext = "otpauth://invalid")

            vm.updateEditorNotes("new notes")
            runCurrent()
            vm.saveEditor(unlocker)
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
            runCurrent()

            assertEquals("new notes", vm.draft.notes)
            assertTrue(vm.draft.hasOtp)
            assertFalse(vm.draft.changed)
        }

    @Test
    fun `an unchanged card number is written back exactly as it was`() =
        detailTest {
            val vm = editing(CARD_PATH, "4111 1111 1111 1111\ncvv: 123")
            assertEquals(EntryType.Card, vm.draft.type)
            assertEquals("4111111111111111", vm.draft.secret)

            vm.updateEditorCardNumber("4111-1111-1111-1111")
            runCurrent()
            assertFalse(vm.draft.changed)
            vm.updateEditorNotes("cvv: 456")
            runCurrent()
            vm.saveEditor(unlocker)
            runCurrent()

            assertEquals("4111 1111 1111 1111\ncvv: 456", store.read(CARD_PATH))
        }

    @Test
    fun `a changed card number is saved as digits only`() =
        detailTest {
            val vm = editing(CARD_PATH, "4111 1111 1111 1111\ncvv: 123")

            vm.updateEditorCardNumber("4242 4242-4242 4242")
            runCurrent()
            assertTrue(vm.draft.changed)
            vm.saveEditor(unlocker)
            runCurrent()

            assertEquals("4242424242424242\ncvv: 123", store.read(CARD_PATH))
        }

    @Test
    fun `the card editor requires a card number`() =
        detailTest {
            val vm = editing(CARD_PATH, "4111111111111111")

            vm.updateEditorCardNumber("")
            runCurrent()
            vm.saveEditor(unlocker)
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
            runCurrent()

            assertEquals("4111111111111111", vm.draft.secret)
            assertFalse(vm.draft.changed)
        }

    @Test
    fun `a copied card number has the card number label`() =
        detailTest {
            val vm = unlocked(CARD_PATH, "4111111111111111")

            vm.copySecret()
            runCurrent()

            assertEquals(listOf(SecretCopy("card number", "4111111111111111", 45_000L)), clipboard.copies)
        }

    @Test
    fun `configuration recreation preserves details and original deadline`() =
        detailTest {
            unlockAnswer = { fakeDecrypted() }
            val viewModel = createViewModel()
            viewModel.onScreenEntered(unlocker)
            runCurrent()
            viewModel.toggleReveal()
            runCurrent()
            advanceTimeBy(50_000)
            viewModel.onLifecycleChanged(resumed = false)
            viewModel.onScreenDisposed(changingConfigurations = true)
            viewModel.onLifecycleChanged(resumed = true)
            viewModel.onScreenEntered(unlocker)
            runCurrent()
            assertEquals(
                UnlockState.Decrypted(entryWithNoFile.path, fakeCredentials, secretRevealed = true),
                viewModel.state.value.unlockState,
            )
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
            unlockAnswer = { fakeDecrypted() }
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
            assertEquals(UnlockState.Decrypted(entryWithNoFile.path, fakeCredentials), viewModel.state.value.unlockState)
            assertEquals(2, unlockCalls)
        }

    @Test
    fun `navigation disposal still locks immediately without automatic reauthentication`() =
        detailTest {
            unlockAnswer = { fakeDecrypted() }
            val viewModel = createViewModel()
            viewModel.onScreenEntered(unlocker)
            runCurrent()
            viewModel.onScreenDisposed(changingConfigurations = false)
            runCurrent()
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
                fakeDecrypted()
            }
            val viewModel = createViewModel()
            viewModel.onScreenEntered(unlocker)
            runCurrent()
            viewModel.onScreenDisposed(changingConfigurations = true)
            viewModel.onScreenEntered(unlocker)
            advanceTimeBy(1_000)
            runCurrent()
            assertEquals(UnlockState.Decrypted(entryWithNoFile.path, fakeCredentials), viewModel.state.value.unlockState)
            assertEquals(1, unlockCalls)
        }

    @Test
    fun `the git status shows the last commit of the entry`() =
        detailTest {
            store.writer.insert(EntryPath("example.com/alice"), null, "password", "", PasswordSource.Given)
            val viewModel = createViewModel(checkNotNull(store.passStore.readEntry(LOGIN_PATH)))

            assertEquals(GitStatus.Tracked(lastCommit), viewModel.state.value.gitStatus)
        }

    @Test
    fun `an entry with no commit shows as untracked`() =
        detailTest {
            val viewModel = createViewModel()

            assertEquals(GitStatus.Untracked, viewModel.state.value.gitStatus)
        }

    @Test
    fun `an unlock without an active session asks for a session`() =
        detailTest {
            unlockAnswer = { throw SessionError.NoActiveSession() }
            val viewModel = createViewModel()

            viewModel.authenticate(unlocker)
            runCurrent()

            assertEquals(UnlockState.NeedsSession, viewModel.state.value.unlockState)
        }

    private companion object {
        const val LOGIN_PATH = "example.com/alice.gpg"
        const val LOGIN = "old password\nnotes"
        const val CARD_PATH = "cards/visa.gpg"
    }
}
