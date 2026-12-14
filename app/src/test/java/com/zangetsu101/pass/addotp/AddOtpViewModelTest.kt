// SPDX-License-Identifier: GPL-3.0-or-later
package com.zangetsu101.pass.addotp

import androidx.lifecycle.SavedStateHandle
import com.zangetsu101.pass.browser.platform.EntryUnlocker
import com.zangetsu101.pass.browser.platform.FakeBrowserClock
import com.zangetsu101.pass.browser.platform.FakeSecretClipboard
import com.zangetsu101.pass.browser.platform.SecretCopy
import com.zangetsu101.pass.decryption.DecryptedEntry
import com.zangetsu101.pass.keymanagement.session.BiometricAuthException
import com.zangetsu101.pass.keymanagement.session.EndReason
import com.zangetsu101.pass.keymanagement.session.SessionError
import com.zangetsu101.pass.otp.OtpLabel
import com.zangetsu101.pass.passstore.InsertPathChecker
import com.zangetsu101.pass.passstore.PassEntry
import com.zangetsu101.pass.preferences.AppPreferences
import com.zangetsu101.pass.testing.FakeSessionOperations
import com.zangetsu101.pass.testing.TestPassStore
import com.zangetsu101.pass.testing.testAppPreferences
import com.zangetsu101.pass.testing.testPassStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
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
class AddOtpViewModelTest {
    private val testDispatcher = StandardTestDispatcher()

    @TempDir lateinit var tempDir: File

    private lateinit var store: TestPassStore
    private lateinit var preferences: AppPreferences
    private val session = FakeSessionOperations()
    private val clipboard = FakeSecretClipboard()
    private var elapsed: Long? = null
    private val clock = FakeBrowserClock(elapsed = { elapsed ?: testDispatcher.scheduler.currentTime }, epochSeconds = 59)

    private var unlockAnswer: suspend (PassEntry) -> DecryptedEntry = { store.decrypt(it) }
    private val unlocker = EntryUnlocker { unlockAnswer(it) }

    @BeforeEach
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
    }

    @AfterEach
    fun tearDown() {
        Dispatchers.resetMain()
    }

    /** Runs [body] with a set-up app and a store that has two GitHub logins and a card. */
    private fun addOtpTest(body: suspend TestScope.() -> Unit) =
        runTest(testDispatcher) {
            store = testPassStore(tempDir)
            preferences = testAppPreferences(tempDir)
            preferences.setRemoteUrl("git@github.com:alice/store.git")
            store.write(GITHUB, "pw\nusername: alice\n")
            store.write("dev/github.com/alice-work.gpg", "work\n")
            store.write("cards/visa/personal.gpg", "4111111111111111\n")
            body()
        }

    private fun TestScope.viewModel(uri: String = LINK): AddOtpViewModel {
        val vm =
            AddOtpViewModel(
                uri,
                SavedStateHandle(),
                clipboard,
                clock,
                store.passStore,
                store.writer,
                InsertPathChecker(store.writer::checkInsertPath),
                session,
                preferences,
            )
        runCurrent()
        vm.onLifecycleChanged(resumed = true)
        return vm
    }

    /** Opens the form and decrypts the entry that it found. */
    private fun TestScope.decrypted(uri: String = LINK) =
        viewModel(uri).apply {
            decrypt(unlocker)
            runCurrent()
        }

    private val AddOtpViewModel.form get() = state.value as AddOtpUiState.Form

    private val AddOtpUiState.Form.commandText get() = command.parts.joinToString(" ") { it.text }

    @Test
    fun `a link that pass cannot read opens the error screen without the secret`() =
        addOtpTest {
            val invalid = viewModel("otpauth://totp/Acme:alice?secret=1").state.value as AddOtpUiState.Rejected
            assertEquals("invalid otpauth uri", invalid.reason)
            assertEquals(OtpLabel("Acme", "alice"), invalid.label)

            val hotp = viewModel("otpauth://hotp/Example:alice?secret=MY&counter=0").state.value as AddOtpUiState.Rejected
            assertEquals("hotp is not supported", hotp.reason)
            assertFalse(hotp.offerSetUp)
        }

    @Test
    fun `a device with no store asks the user to set up pass first`() =
        addOtpTest {
            preferences.setRemoteUrl("")

            val rejected = viewModel().state.value as AddOtpUiState.Rejected

            assertEquals("set up pass.android first", rejected.reason)
            assertTrue(rejected.offerSetUp)
        }

    @Test
    fun `the best match fills the path and the other matches are suggestions`() =
        addOtpTest {
            val form = viewModel().form

            assertEquals("dev/github.com/alice", form.path)
            assertEquals(GITHUB, (form.target as OtpTarget.Existing).entry.path)
            assertEquals(listOf("dev/github.com/alice-work"), form.otherMatches)
            assertEquals(TargetUnlock.Locked, form.unlock)
            assertFalse(form.canSave)
        }

    @Test
    fun `with no match the path is the default path for a new entry`() =
        addOtpTest {
            val form = viewModel("otpauth://totp/Amazon%20Web%20Services:alice?secret=JBSWY3DPEHPK3PXP").form

            assertEquals("otp/amazon-web-services/alice", form.path)
            assertEquals(OtpTarget.New, form.target)
            assertEquals("pass otp insert otp/amazon-web-services/alice", form.commandText)
            assertTrue(form.canSave)
        }

    @Test
    fun `a card or an invalid path cannot take the otp`() =
        addOtpTest {
            val vm = viewModel()

            vm.updatePath("cards/visa/personal")
            assertEquals(OtpTarget.Invalid("a card cannot hold an otp"), vm.form.target)
            vm.updatePath("cards/visa/new")
            assertEquals(OtpTarget.Invalid("a card cannot hold an otp"), vm.form.target)
            vm.updatePath("dev//alice")
            assertEquals(OtpTarget.Invalid("path has an empty segment"), vm.form.target)
            assertFalse(vm.form.canSave)
        }

    @Test
    fun `a decrypt shows the entry and a save appends the otp line`() =
        addOtpTest {
            val vm = decrypted()
            val unlock = vm.form.unlock as TargetUnlock.Decrypted
            assertEquals("pw", String(unlock.credentials.secret))
            assertEquals("pass otp append dev/github.com/alice", vm.form.commandText)
            assertNull(vm.form.replacedOtp)
            assertEquals("+ 1 otp line", vm.form.lineSummary)

            vm.save()
            runCurrent()

            val saved = vm.state.value as AddOtpUiState.Saved
            assertEquals(GITHUB, saved.entry.path)
            assertEquals("pw\nusername: alice\n$LINK\n", store.read(GITHUB))
            assertEquals(listOf("Append OTP secret for dev/github.com/alice."), store.git.messages)
        }

    @Test
    fun `an entry with an otp line shows the replace and its force flag`() =
        addOtpTest {
            store.write(GITHUB, "pw\notpauth://totp/GitHub:alice-old?secret=MY\n")

            val vm = decrypted()

            assertEquals("GitHub · alice-old", vm.form.replacedOtp?.name)
            assertEquals("pass otp append -f dev/github.com/alice", vm.form.commandText)
            assertEquals("replaces the otp line", vm.form.lineSummary)
        }

    @Test
    fun `the replace row names an old line that pass cannot read`() =
        addOtpTest {
            store.write(GITHUB, "pw\notpauth://hotp/Old:bob?secret=MY&counter=0\n")

            val vm = decrypted()

            assertEquals("Old · bob", vm.form.replacedOtp?.name)
        }

    @Test
    fun `another path, a cancelled prompt or the end of the session locks the form`() =
        addOtpTest {
            val vm = decrypted()

            vm.updatePath("dev/github.com/alice-work")
            assertEquals(TargetUnlock.Locked, vm.form.unlock)

            vm.decrypt(unlocker)
            runCurrent()
            session.endSession(EndReason.TIMEOUT)
            runCurrent()
            assertEquals(TargetUnlock.Locked, vm.form.unlock)

            session.createSession("testpass")
            unlockAnswer = { throw BiometricAuthException("cancelled") }
            vm.decrypt(unlocker)
            runCurrent()
            assertEquals(TargetUnlock.Locked, vm.form.unlock)
        }

    @Test
    fun `the decrypted entry locks after a minute as on entry detail`() =
        addOtpTest {
            val vm = decrypted()

            advanceTimeBy(59_999)
            assertTrue(vm.form.unlock is TargetUnlock.Decrypted)
            advanceTimeBy(2)
            assertEquals(TargetUnlock.Locked, vm.form.unlock)

            vm.decrypt(unlocker)
            runCurrent()
            vm.onLifecycleChanged(resumed = false)
            elapsed = testScheduler.currentTime + 60_000
            vm.onLifecycleChanged(resumed = true)
            assertEquals(TargetUnlock.Locked, vm.form.unlock)
        }

    @Test
    fun `a paused screen hides the decrypted entry until it resumes`() =
        addOtpTest {
            val vm = decrypted()

            vm.onLifecycleChanged(resumed = false)
            assertEquals(TargetUnlock.Locked, vm.form.shownUnlock)

            vm.onLifecycleChanged(resumed = true)
            assertTrue(vm.form.shownUnlock is TargetUnlock.Decrypted)
        }

    @Test
    fun `copies go to the clipboard with the timeout from the settings`() =
        addOtpTest {
            preferences.setClipboardTimeout(30)
            val vm = decrypted()

            vm.copyCode()
            vm.copySecret()

            assertEquals(
                listOf(SecretCopy("otp", "996554", 30_000), SecretCopy("password", "pw", 30_000)),
                clipboard.copies,
            )
            assertTrue(vm.form.codeCopied)
        }

    @Test
    fun `a decrypt with no session asks for the passphrase`() =
        addOtpTest {
            unlockAnswer = { throw SessionError.NoActiveSession() }
            val vm = decrypted()

            assertEquals(TargetUnlock.NeedsSession, vm.form.unlock)
            vm.cancelSession()
            assertEquals(TargetUnlock.Locked, vm.form.unlock)
        }

    @Test
    fun `a save to a new path makes an OTP-only Entry`() =
        addOtpTest {
            val vm = viewModel()
            vm.updatePath("otp/github/alice")
            assertEquals("1 line · otp only", vm.form.lineSummary)

            vm.save()
            runCurrent()

            val saved = vm.state.value as AddOtpUiState.Saved
            assertEquals("otp/github/alice.gpg", saved.entry.path)
            assertEquals("$LINK\n", store.read("otp/github/alice.gpg"))
            assertEquals(listOf("Add OTP secret for otp/github/alice to store."), store.git.messages)
        }

    @Test
    fun `a failed save shows its message and keeps the form`() =
        addOtpTest {
            val vm = viewModel()
            vm.updatePath("dev/GitHub.com/bob")
            vm.save()
            runCurrent()
            assertEquals("\"GitHub.com\" conflicts with \"github.com\" on windows", vm.form.error)

            vm.updatePath("otp/github/alice")
            store.write("otp/github/alice.gpg", "pw\n")
            vm.save()
            runCurrent()
            assertEquals("entry changed on disk · check the path and try again", vm.form.error)
            assertFalse(vm.form.saving)
            assertEquals("pw\n", store.read("otp/github/alice.gpg"))

            vm.updatePath("otp/github/bob")
            assertNull(vm.form.error)
        }

    private companion object {
        const val LINK = "otpauth://totp/GitHub:alice?secret=JBSWY3DPEHPK3PXP&issuer=GitHub"
        const val GITHUB = "dev/github.com/alice.gpg"
    }
}
