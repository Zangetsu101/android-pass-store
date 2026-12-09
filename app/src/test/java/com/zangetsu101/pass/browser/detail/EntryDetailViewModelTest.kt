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
import com.zangetsu101.pass.decryption.RawEntry
import com.zangetsu101.pass.gitsync.FileCommitInfo
import com.zangetsu101.pass.gitsync.GitSync
import com.zangetsu101.pass.keymanagement.session.BiometricAuthException
import com.zangetsu101.pass.keymanagement.session.EndReason
import com.zangetsu101.pass.keymanagement.session.SessionError
import com.zangetsu101.pass.keymanagement.session.SessionOperations
import com.zangetsu101.pass.keymanagement.session.SessionState
import com.zangetsu101.pass.passstore.EntryType
import com.zangetsu101.pass.passstore.EntryWriter
import com.zangetsu101.pass.passstore.PassEntry
import com.zangetsu101.pass.passstore.PasswordSource
import com.zangetsu101.pass.passstore.SavedEntry
import com.zangetsu101.pass.preferences.AppPreferences
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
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
import java.io.File
import java.time.Instant

@OptIn(ExperimentalCoroutinesApi::class)
class EntryDetailViewModelTest {
    private val testDispatcher = StandardTestDispatcher()

    private val mockGitSync = mockk<GitSync>()
    private val mockSessionOperations = mockk<SessionOperations>()
    private val mockWriter = mockk<EntryWriter>()
    private val mockAppPreferences = mockk<AppPreferences>()
    private val clipboard = FakeSecretClipboard()
    private val clock = FakeBrowserClock(elapsed = { testDispatcher.scheduler.currentTime })
    private var unlockCalls = 0
    private var unlockAnswer: suspend (PassEntry) -> DecryptedEntry = { error("the test did not set an unlock answer") }
    private val unlocker =
        EntryUnlocker { entry ->
            unlockCalls++
            unlockAnswer(entry)
        }

    private val fakeEntry =
        PassEntry(
            path = "test/secret.gpg",
            domain = "example.com",
            username = "user@example.com",
            encryptedFile = File("test/secret.gpg"),
        )

    private val fakeCredentials =
        Credentials(
            secret = "p4ssw0rd".toCharArray(),
            notes = "private notes\ncvv: 123",
            username = "user@example.com",
        )

    private fun givenOtpEntry() {
        val otp =
            com.zangetsu101.pass.otp
                .parseOtp("otpauth://totp/test?secret=GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ")
        unlockAnswer = { DecryptedEntry(fakeCredentials.copy(otp = otp)) }
    }

    @Test
    fun `the header name is the file name before decryption and the Username Line after it`() {
        val credentials = fakeCredentials.copy(username = "alice")

        assertEquals("user@example.com", UnlockState.Idle.headerName(fakeEntry))
        assertEquals("alice", UnlockState.Decrypted(credentials).headerName(fakeEntry))
    }

    @BeforeEach
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
        coEvery { mockGitSync.lastCommitForFile(any()) } returns null
        every { mockAppPreferences.clipboardTimeoutSeconds } returns flowOf(45)
        every { mockSessionOperations.sessionState } returns MutableStateFlow(SessionState.Active)
    }

    @Test
    fun `OTP copy is sensitive uses settings and resets hint without extending lock`() =
        runTest {
            givenOtpEntry()
            every { mockAppPreferences.clipboardTimeoutSeconds } returns flowOf(12)
            // RFC 6238 gives 94287082 for this secret at 59 seconds. The entry uses 6 digits.
            clock.epochSeconds = 59
            val vm = createViewModel()
            vm.authenticate(unlocker)
            runCurrent()
            vm.copyOtp()
            assertEquals(listOf(SecretCopy("otp", "287082", 12000L)), clipboard.copies)
            assertEquals(Copied.OtpCode, (vm.state.value.unlockState as UnlockState.Decrypted).copied)
            advanceTimeBy(1501)
            runCurrent()
            assertEquals(null, (vm.state.value.unlockState as UnlockState.Decrypted).copied)
            advanceTimeBy(58500)
            runCurrent()
            assertTrue(vm.state.value.unlockState is UnlockState.Idle)
            vm.copyOtp()
            assertEquals(1, clipboard.copies.size)
        }

    @Test
    fun `confirmation cannot delete after the session ends`() =
        runTest {
            val session = MutableStateFlow<SessionState>(SessionState.Active)
            every { mockSessionOperations.sessionState } returns session
            val original = DecryptedEntry(fakeCredentials, RawEntry("old password", byteArrayOf(1)))
            unlockAnswer = { original }
            val vm = createViewModel()

            vm.requestDelete()
            assertEquals(EntryDeletion.Idle, vm.state.value.deletion)
            vm.authenticate(unlocker)
            runCurrent()
            vm.requestDelete()
            assertEquals(EntryDeletion.Confirming, vm.state.value.deletion)

            session.value = SessionState.Inactive(EndReason.TIMEOUT)
            vm.confirmDelete()
            runCurrent()

            assertEquals(EntryDeletion.Idle, vm.state.value.deletion)
            coVerify(exactly = 0) { mockWriter.delete(any(), any()) }
        }

    @Test
    fun `an open draft can be saved after the session expires`() =
        runTest {
            val session = MutableStateFlow<SessionState>(SessionState.Active)
            every { mockSessionOperations.sessionState } returns session
            val rawEntry = RawEntry("old password\nnotes", byteArrayOf(1, 2, 3))
            val original = DecryptedEntry(fakeCredentials, rawEntry)
            unlockAnswer = { original }
            val saved = fakeCredentials.copy(secret = "newpassword".toCharArray(), notes = "notes")
            val commit = FileCommitInfo("abc1234", Instant.EPOCH)
            coEvery {
                mockWriter.save(
                    fakeEntry,
                    match {
                        it.ciphertextDigest.contentEquals(rawEntry.ciphertextDigest)
                    },
                    "newpassword",
                    "notes",
                    PasswordSource.Given,
                )
            } returns
                SavedEntry(DecryptedEntry(saved, RawEntry("newpassword\nnotes", byteArrayOf(4))), commit)
            val vm = createViewModel()

            vm.authenticate(unlocker)
            runCurrent()
            assertEquals(EntryDetailMode.ViewEntry, vm.state.value.mode)
            vm.startEditing()
            vm.updateEditorPassword("new password\t")
            session.value = SessionState.Inactive(EndReason.TIMEOUT)
            runCurrent()
            assertEquals(
                "newpassword",
                (vm.state.value.mode as EntryDetailMode.EditEntry).draft.secret,
            )

            vm.saveEditor()
            runCurrent()

            assertEquals(EntryDetailMode.ViewEntry, vm.state.value.mode)
            assertEquals(UnlockState.Decrypted(saved, canEdit = false), vm.state.value.unlockState)
            assertEquals(GitStatus.Tracked(commit), vm.state.value.gitStatus)
            vm.startEditing()
            assertEquals(EntryDetailMode.ViewEntry, vm.state.value.mode)
            advanceTimeBy(60_000)
            runCurrent()
            assertEquals(UnlockState.Idle, vm.state.value.unlockState)
        }

    @Test
    fun `a save after a manual session end locks the saved entry`() =
        runTest {
            val session = MutableStateFlow<SessionState>(SessionState.Active)
            every { mockSessionOperations.sessionState } returns session
            val rawEntry = RawEntry("old password\nnotes", byteArrayOf(1))
            unlockAnswer = { DecryptedEntry(fakeCredentials, rawEntry) }
            val commit = FileCommitInfo("abc1234", Instant.EPOCH)
            coEvery { mockWriter.save(fakeEntry, any(), "newpassword", "notes", PasswordSource.Given) } returns
                SavedEntry(DecryptedEntry(fakeCredentials, RawEntry("newpassword\nnotes", byteArrayOf(2))), commit)
            val vm = createViewModel()
            vm.authenticate(unlocker)
            runCurrent()
            vm.startEditing()
            vm.updateEditorPassword("newpassword")
            vm.saveEditor()
            session.value = SessionState.Inactive(EndReason.MANUAL)
            runCurrent()

            assertEquals(UnlockState.Idle, vm.state.value.unlockState)
            assertEquals(EntryDetailMode.ViewEntry, vm.state.value.mode)
            assertEquals(GitStatus.Tracked(commit), vm.state.value.gitStatus)
        }

    @Test
    fun `a regenerate in the editor saves with the generated source until the user types`() =
        runTest {
            val rawEntry = RawEntry("old password\nnotes", byteArrayOf(1))
            unlockAnswer = { DecryptedEntry(fakeCredentials, rawEntry) }
            val saved = SavedEntry(DecryptedEntry(fakeCredentials, rawEntry), FileCommitInfo("abc1234", Instant.EPOCH))
            coEvery { mockWriter.save(fakeEntry, any(), any(), "notes", any()) } returns saved
            val vm = createViewModel()
            vm.authenticate(unlocker)
            runCurrent()
            vm.startEditing()

            fun draft() = (vm.state.value.mode as EntryDetailMode.EditEntry).draft

            vm.updateEditorGenerator(draft().passwordDraft().settings.withLength(32))
            val generated = draft().secret
            assertEquals(32, generated.length)
            assertTrue(draft().passwordDraft().generated)
            assertEquals(PasswordSource.Generated, draft().plan.passwordSource)

            vm.updateEditorPassword(generated + "x")
            assertFalse(draft().passwordDraft().generated)
            assertEquals(PasswordSource.Given, draft().plan.passwordSource)

            vm.regenerateEditorPassword()
            vm.updateEditorNotes("new notes")
            assertEquals(PasswordSource.Given, draft().plan.passwordSource)
            vm.updateEditorNotes("notes")
            assertEquals(32, draft().secret.length)
            val regenerated = draft().secret
            vm.saveEditor()
            runCurrent()

            coVerify { mockWriter.save(fakeEntry, any(), regenerated, "notes", PasswordSource.Generated) }
        }

    @Test
    fun `the editor requires a password when the original login has one`() =
        runTest {
            val rawEntry = RawEntry("password", byteArrayOf())
            unlockAnswer = { DecryptedEntry(fakeCredentials, rawEntry) }
            val vm = createViewModel()
            vm.authenticate(unlocker)
            runCurrent()
            vm.startEditing()
            assertFalse(
                (vm.state.value.mode as EntryDetailMode.EditEntry).draft.changed,
            )

            vm.updateEditorPassword("  \t")
            vm.saveEditor()

            assertEquals(
                "password cannot be empty",
                (vm.state.value.mode as EntryDetailMode.EditEntry).draft.error,
            )
            coVerify(exactly = 0) { mockWriter.save(any(), any(), any(), any(), any()) }
            vm.discardEditor()
            assertEquals(EntryDetailMode.ViewEntry, vm.state.value.mode)
        }

    @Test
    fun `OTP only drafts can save notes with an empty password and still lock on later expiry`() =
        runTest {
            val session = MutableStateFlow<SessionState>(SessionState.Active)
            every { mockSessionOperations.sessionState } returns session
            val rawEntry = RawEntry("otpauth://invalid", byteArrayOf())
            val original = fakeCredentials.copy(secret = charArrayOf(), notes = "")
            unlockAnswer = { DecryptedEntry(original, rawEntry) }
            val saved = original.copy(notes = "new notes")
            coEvery { mockWriter.save(fakeEntry, any(), "", "new notes", PasswordSource.Given) } returns
                SavedEntry(
                    DecryptedEntry(saved, RawEntry("otpauth://invalid\nnew notes", byteArrayOf(4))),
                    FileCommitInfo("abc1234", Instant.EPOCH),
                )
            val vm = createViewModel()
            vm.authenticate(unlocker)
            runCurrent()
            vm.startEditing()
            vm.updateEditorNotes("new notes")
            vm.saveEditor()
            runCurrent()
            assertEquals(saved, (vm.state.value.unlockState as UnlockState.Decrypted).credentials)
            assertEquals(EntryDetailMode.ViewEntry, vm.state.value.mode)

            vm.startEditing()
            val reopened = (vm.state.value.mode as EntryDetailMode.EditEntry).draft
            assertEquals("new notes", reopened.notes)
            assertTrue(reopened.hasOtp)
            assertFalse(reopened.changed)
            vm.discardEditor()

            session.value = SessionState.Inactive(EndReason.TIMEOUT)
            runCurrent()

            assertTrue(vm.state.value.unlockState is UnlockState.Failed)
        }

    @AfterEach
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private val cardEntry = PassEntry("cards/visa.gpg", null, "visa", File("cards/visa.gpg"), isCard = true)

    private fun TestScope.editCard(plaintext: String): EntryDetailViewModel {
        val rawEntry = RawEntry(plaintext, byteArrayOf(1))
        val decrypted = DecryptedEntry(fakeCredentials, rawEntry)
        unlockAnswer = { decrypted }
        coEvery { mockWriter.save(any(), any(), any(), any(), any()) } returns
            SavedEntry(decrypted, FileCommitInfo("abc1234", Instant.EPOCH))
        val vm = createViewModel(cardEntry)
        vm.authenticate(unlocker)
        runCurrent()
        vm.startEditing()
        return vm
    }

    private val EntryDetailViewModel.draft get() = (state.value.mode as EntryDetailMode.EditEntry).draft

    private fun EntryEditorState.passwordDraft() = (secretDraft as SecretDraft.Password).draft

    @Test
    fun `an unchanged card number is written back exactly as it was`() =
        runTest {
            val vm = editCard("4111 1111 1111 1111\ncvv: 123")
            assertEquals(EntryType.Card, vm.draft.type)
            assertEquals("4111111111111111", vm.draft.secret)

            vm.updateEditorCardNumber("4111-1111-1111-1111")
            assertFalse(vm.draft.changed)
            vm.updateEditorNotes("cvv: 456")
            vm.saveEditor()
            runCurrent()

            coVerify { mockWriter.save(cardEntry, any(), "4111 1111 1111 1111", "cvv: 456", PasswordSource.Given) }
        }

    @Test
    fun `a changed card number is saved as digits only`() =
        runTest {
            val vm = editCard("4111 1111 1111 1111\ncvv: 123")

            vm.updateEditorCardNumber("4242 4242 4242 4242")
            assertTrue(vm.draft.changed)
            vm.saveEditor()
            runCurrent()

            coVerify { mockWriter.save(cardEntry, any(), "4242424242424242", "cvv: 123", PasswordSource.Given) }
        }

    @Test
    fun `the card editor requires a card number`() =
        runTest {
            val vm = editCard("4111111111111111")

            vm.updateEditorCardNumber("")
            vm.saveEditor()

            assertEquals("card number cannot be empty", vm.draft.error)
            coVerify(exactly = 0) { mockWriter.save(any(), any(), any(), any(), any()) }
        }

    @Test
    fun `the password generator does not change a card number`() =
        runTest {
            val vm = editCard("4111111111111111")

            vm.regenerateEditorPassword()
            vm.updateEditorPassword("hunter2")

            assertEquals("4111111111111111", vm.draft.secret)
            assertFalse(vm.draft.changed)
        }

    @Test
    fun `a copied card number has the card number label`() =
        runTest {
            unlockAnswer = { DecryptedEntry(fakeCredentials.copy(secret = "4111111111111111".toCharArray())) }
            val vm = createViewModel(cardEntry)
            vm.authenticate(unlocker)
            runCurrent()

            vm.copySecret()

            assertEquals(listOf(SecretCopy("card number", "4111111111111111", 45_000L)), clipboard.copies)
        }

    private fun createViewModel(entry: PassEntry = fakeEntry) =
        EntryDetailViewModel(
            entry = entry,
            clipboard = clipboard,
            clock = clock,
            sessionOperations = mockSessionOperations,
            gitSync = mockGitSync,
            appPreferences = mockAppPreferences,
            entryWriter = mockWriter,
        ).apply { onLifecycleChanged(resumed = true) }

    private fun TestScope.collectStates(viewModel: EntryDetailViewModel): MutableList<EntryDetailUiState> {
        val states = mutableListOf<EntryDetailUiState>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { viewModel.state.collect { states += it } }
        return states
    }

    @Test
    fun `a paused screen hides the details and a resume before the deadline shows them again`() =
        runTest(testDispatcher) {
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
        runTest(testDispatcher) {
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
            viewModel.toggleReveal()
            viewModel.copySecret()
            assertEquals(UnlockState.Idle, viewModel.state.value.unlockState)
            assertTrue(clipboard.copies.isEmpty())

            viewModel.authenticate(unlocker)
            runCurrent()
            assertEquals(UnlockState.Decrypted(fakeCredentials), viewModel.state.value.unlockState)
            assertEquals(2, unlockCalls)
        }

    @Test
    fun `details that decrypt while the screen is paused show only after a resume`() =
        runTest(testDispatcher) {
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
        runTest(testDispatcher) {
            val session = MutableStateFlow<SessionState>(SessionState.Active)
            every { mockSessionOperations.sessionState } returns session
            unlockAnswer = { DecryptedEntry(fakeCredentials) }
            val viewModel = createViewModel()
            viewModel.authenticate(unlocker)
            runCurrent()
            viewModel.onLifecycleChanged(resumed = false)

            session.value = SessionState.Inactive(EndReason.MANUAL)
            runCurrent()
            viewModel.onLifecycleChanged(resumed = true)

            assertEquals(UnlockState.Failed("Session ended — unlock again"), viewModel.state.value.unlockState)
        }

    @Test
    fun `configuration recreation preserves details and original deadline`() =
        runTest(testDispatcher) {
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
            assertTrue((viewModel.state.value.unlockState as UnlockState.Decrypted).secretRevealed)
            advanceTimeBy(10_000)
            runCurrent()
            assertEquals(UnlockState.Idle, viewModel.state.value.unlockState)
            assertEquals(1, unlockCalls)
        }

    @Test
    fun `recreation after original deadline stays locked until explicit decrypt`() =
        runTest(testDispatcher) {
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
            assertTrue(viewModel.state.value.unlockState is UnlockState.Decrypted)
            assertEquals(2, unlockCalls)
        }

    @Test
    fun `navigation disposal still locks immediately without automatic reauthentication`() =
        runTest(testDispatcher) {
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
        runTest(testDispatcher) {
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
            assertTrue(viewModel.state.value.unlockState is UnlockState.Decrypted)
            assertEquals(1, unlockCalls)
        }

    @Test
    fun `entry locks sixty seconds after decryption without ending session`() =
        runTest(testDispatcher) {
            unlockAnswer = { DecryptedEntry(fakeCredentials) }
            val viewModel = createViewModel()
            viewModel.authenticate(unlocker)
            runCurrent()
            advanceTimeBy(59_999)
            assertTrue(viewModel.state.value.unlockState is UnlockState.Decrypted)
            advanceTimeBy(1)
            runCurrent()
            assertEquals(UnlockState.Idle, viewModel.state.value.unlockState)
            assertEquals(SessionState.Active, mockSessionOperations.sessionState.value)
        }

    @Test
    fun `reveal and copy never extend the original deadline`() =
        runTest(testDispatcher) {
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
        runTest(testDispatcher) {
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
        runTest(testDispatcher) {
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
        runTest(testDispatcher) {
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
            assertTrue(viewModel.state.value.unlockState is UnlockState.Decrypted)
            advanceTimeBy(10_000)
            runCurrent()
            assertEquals(UnlockState.Idle, viewModel.state.value.unlockState)
        }

    @Test
    fun `navigation during decryption cannot repopulate details`() =
        runTest(testDispatcher) {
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
        runTest(testDispatcher) {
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
            assertTrue(viewModel.state.value.unlockState is UnlockState.Decrypted)
            advanceTimeBy(1)
            runCurrent()
            assertEquals(UnlockState.Idle, viewModel.state.value.unlockState)
        }

    @Test
    fun `init - lastCommitForFile returns commit info sets GitStatus Tracked`() =
        runTest(testDispatcher) {
            val commitInfo =
                FileCommitInfo(
                    commitHash = "abc123",
                    commitTime = Instant.parse("2024-01-01T00:00:00Z"),
                )
            coEvery { mockGitSync.lastCommitForFile(fakeEntry.path) } returns commitInfo
            val viewModel = createViewModel()

            runCurrent()

            assertEquals(GitStatus.Tracked(commitInfo), viewModel.state.value.gitStatus)
        }

    @Test
    fun `init - lastCommitForFile returns null sets GitStatus Untracked`() =
        runTest(testDispatcher) {
            val viewModel = createViewModel()

            runCurrent()

            assertEquals(GitStatus.Untracked, viewModel.state.value.gitStatus)
        }

    @Test
    fun `init - clipboardTimeoutSeconds pref value reflected in state`() =
        runTest(testDispatcher) {
            every { mockAppPreferences.clipboardTimeoutSeconds } returns flowOf(30)
            val viewModel = createViewModel()

            runCurrent()

            assertEquals(30, viewModel.state.value.clipboardTimeoutSeconds)
        }

    @Test
    fun `authenticate when unlockState is Decrypting is no-op`() =
        runTest(testDispatcher) {
            unlockAnswer = { DecryptedEntry(fakeCredentials) }
            val viewModel = createViewModel()
            runCurrent()

            // First call sets Decrypting; coroutine body not yet run (StandardTestDispatcher)
            viewModel.authenticate(unlocker)
            assertEquals(UnlockState.Decrypting, viewModel.state.value.unlockState)

            // Second call — guard triggers, no-op
            viewModel.authenticate(unlocker)
            runCurrent()

            assertEquals(1, unlockCalls)
        }

    @Test
    fun `authenticate success sets unlockState to Decrypted`() =
        runTest(testDispatcher) {
            unlockAnswer = { DecryptedEntry(fakeCredentials) }
            val viewModel = createViewModel()
            runCurrent()

            viewModel.authenticate(unlocker)
            runCurrent()

            assertEquals(UnlockState.Decrypted(fakeCredentials), viewModel.state.value.unlockState)
        }

    @Test
    fun `authenticate BiometricAuthException resets unlockState to Idle`() =
        runTest(testDispatcher) {
            unlockAnswer = { throw BiometricAuthException("cancelled") }
            val viewModel = createViewModel()
            runCurrent()

            viewModel.authenticate(unlocker)
            runCurrent()

            assertEquals(UnlockState.Idle, viewModel.state.value.unlockState)
        }

    @Test
    fun `authenticate SessionError NoActiveSession sets unlockState to Failed with session message`() =
        runTest(testDispatcher) {
            unlockAnswer = { throw SessionError.NoActiveSession() }
            val viewModel = createViewModel()
            runCurrent()

            viewModel.authenticate(unlocker)
            runCurrent()

            assertEquals(
                UnlockState.Failed("Session expired — return to home and unlock"),
                viewModel.state.value.unlockState,
            )
        }

    @Test
    fun `authenticate DecryptionError sets unlockState to Failed with error message`() =
        runTest(testDispatcher) {
            unlockAnswer = { throw DecryptionError("Bad key") }
            val viewModel = createViewModel()
            runCurrent()

            viewModel.authenticate(unlocker)
            runCurrent()

            assertEquals(UnlockState.Failed("Bad key"), viewModel.state.value.unlockState)
        }

    @Test
    fun `toggleReveal when Decrypted toggles secretRevealed`() =
        runTest(testDispatcher) {
            unlockAnswer = { DecryptedEntry(fakeCredentials) }
            val viewModel = createViewModel()
            runCurrent()
            viewModel.authenticate(unlocker)
            runCurrent()

            assertFalse((viewModel.state.value.unlockState as UnlockState.Decrypted).secretRevealed)

            viewModel.toggleReveal()
            assertTrue((viewModel.state.value.unlockState as UnlockState.Decrypted).secretRevealed)

            viewModel.toggleReveal()
            assertFalse((viewModel.state.value.unlockState as UnlockState.Decrypted).secretRevealed)
        }

    @Test
    fun `copySecret keeps clipboard alarm independent of entry expiry`() =
        runTest(testDispatcher) {
            val timeoutSeconds = 90
            every { mockAppPreferences.clipboardTimeoutSeconds } returns flowOf(timeoutSeconds)
            unlockAnswer = { DecryptedEntry(fakeCredentials) }

            val viewModel = createViewModel()
            runCurrent()
            viewModel.authenticate(unlocker)
            runCurrent()

            viewModel.copySecret()

            assertEquals(Copied.Secret, (viewModel.state.value.unlockState as UnlockState.Decrypted).copied)

            advanceTimeBy(delayTimeMillis = timeoutSeconds * 1000L + 1)
            runCurrent()

            assertEquals(UnlockState.Idle, viewModel.state.value.unlockState)
            assertEquals(listOf(SecretCopy("password", "p4ssw0rd", 90_000L)), clipboard.copies)
        }

    @Test
    fun `a field copy is sensitive and takes the copied mark`() =
        runTest(testDispatcher) {
            every { mockAppPreferences.clipboardTimeoutSeconds } returns flowOf(12)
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
            assertEquals(Copied.Field(1), (viewModel.state.value.unlockState as UnlockState.Decrypted).copied)

            viewModel.copySecret()
            assertEquals(Copied.Secret, (viewModel.state.value.unlockState as UnlockState.Decrypted).copied)

            viewModel.copyField(0)
            advanceTimeBy(12_001)
            runCurrent()
            assertEquals(null, (viewModel.state.value.unlockState as UnlockState.Decrypted).copied)
        }

    @Test
    fun `the end of the OTP hint keeps a later copied mark`() =
        runTest(testDispatcher) {
            givenOtpEntry()
            val viewModel = createViewModel()
            runCurrent()
            viewModel.authenticate(unlocker)
            runCurrent()

            viewModel.copyOtp()
            viewModel.copySecret()
            advanceTimeBy(1501)
            runCurrent()

            assertEquals(Copied.Secret, (viewModel.state.value.unlockState as UnlockState.Decrypted).copied)
        }

    @Test
    fun `a tap on a secret field shows its value and a second tap blurs it again`() =
        runTest(testDispatcher) {
            val credentials = fakeCredentials.copy(notes = "username: alice\npin: 4821\ncvv: 123")
            unlockAnswer = { DecryptedEntry(credentials) }
            val viewModel = createViewModel()
            runCurrent()
            viewModel.authenticate(unlocker)
            runCurrent()

            viewModel.toggleFieldReveal(1)
            viewModel.toggleFieldReveal(2)
            assertEquals(setOf(1, 2), (viewModel.state.value.unlockState as UnlockState.Decrypted).revealedFields)

            viewModel.toggleFieldReveal(1)
            assertEquals(setOf(2), (viewModel.state.value.unlockState as UnlockState.Decrypted).revealedFields)
        }

    @Test
    fun `the decrypted state splits the notes into fields and lines`() =
        runTest(testDispatcher) {
            unlockAnswer = { DecryptedEntry(fakeCredentials) }
            val viewModel = createViewModel()
            runCurrent()
            viewModel.authenticate(unlocker)
            runCurrent()

            val notes = (viewModel.state.value.unlockState as UnlockState.Decrypted).notes
            assertEquals(listOf("cvv"), notes.fields.map { it.key })
            assertEquals(listOf("private notes"), notes.lines)
        }
}
