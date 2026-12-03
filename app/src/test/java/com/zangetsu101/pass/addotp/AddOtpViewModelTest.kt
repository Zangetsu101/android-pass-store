// SPDX-License-Identifier: GPL-3.0-or-later
package com.zangetsu101.pass.addotp

import android.content.Context
import android.os.SystemClock
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.SavedStateHandle
import com.zangetsu101.pass.browser.EntryPathChecker
import com.zangetsu101.pass.browser.InsertPathCheck
import com.zangetsu101.pass.decryption.DecryptedEntry
import com.zangetsu101.pass.decryption.Decryption
import com.zangetsu101.pass.decryption.EntryEditSource
import com.zangetsu101.pass.decryption.RawEntry
import com.zangetsu101.pass.decryption.parseCredentials
import com.zangetsu101.pass.gitsync.FileCommitInfo
import com.zangetsu101.pass.keymanagement.session.BiometricAuthException
import com.zangetsu101.pass.keymanagement.session.EndReason
import com.zangetsu101.pass.keymanagement.session.SessionError
import com.zangetsu101.pass.keymanagement.session.SessionOperations
import com.zangetsu101.pass.keymanagement.session.SessionState
import com.zangetsu101.pass.otp.OtpLabel
import com.zangetsu101.pass.passstore.EntryPath
import com.zangetsu101.pass.passstore.EntrySaveError
import com.zangetsu101.pass.passstore.EntryWriter
import com.zangetsu101.pass.passstore.PassEntry
import com.zangetsu101.pass.passstore.PassStore
import com.zangetsu101.pass.passstore.SavedEntry
import com.zangetsu101.pass.preferences.AppPreferences
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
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
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.io.File
import java.time.Instant

@OptIn(ExperimentalCoroutinesApi::class)
class AddOtpViewModelTest {
    private val testDispatcher = StandardTestDispatcher()
    private val link = "otpauth://totp/GitHub:alice?secret=JBSWY3DPEHPK3PXP&issuer=GitHub"
    private val passStore = mockk<PassStore>(relaxed = true)
    private val index = MutableStateFlow(emptyList<PassEntry>())
    private val decryption = mockk<Decryption>()
    private val writer = mockk<EntryWriter>()
    private val checker = mockk<EntryPathChecker>()
    private val session = MutableStateFlow<SessionState>(SessionState.Active)
    private val sessionOperations = mockk<SessionOperations>()
    private val preferences = mockk<AppPreferences>()
    private val activity = mockk<FragmentActivity>(relaxed = true)
    private val commit = FileCommitInfo("abc1234", Instant.EPOCH)
    private var elapsed: Long? = null

    private fun entry(path: String): PassEntry {
        val parts = path.split('/')
        return PassEntry("$path.gpg", parts.getOrNull(parts.size - 2), parts.last(), File("$path.gpg"))
    }

    private val github = entry("dev/github.com/alice")
    private val githubWork = entry("dev/github.com/alice-work")

    private fun decrypted(plaintext: String) = DecryptedEntry(parseCredentials(plaintext, "alice"), RawEntry(plaintext, byteArrayOf(1)))

    @BeforeEach
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
        mockkStatic(SystemClock::class)
        every { SystemClock.elapsedRealtime() } answers { elapsed ?: testDispatcher.scheduler.currentTime }
        index.value = listOf(githubWork, github, entry("cards/visa/personal").copy(isCard = true))
        every { passStore.index } returns index
        every { preferences.remoteUrl } returns flowOf("git@github.com:alice/store.git")
        every { preferences.clipboardTimeoutSeconds } returns flowOf(45)
        every { sessionOperations.sessionState } returns session
    }

    @AfterEach
    fun tearDown() {
        Dispatchers.resetMain()
        unmockkStatic(SystemClock::class)
    }

    private fun TestScope.viewModel(uri: String = link): AddOtpViewModel {
        val vm =
            AddOtpViewModel(
                uri,
                SavedStateHandle(),
                mockk<Context>(relaxed = true),
                passStore,
                decryption,
                writer,
                checker,
                sessionOperations,
                preferences,
            )
        runCurrent()
        return vm
    }

    private val AddOtpViewModel.form get() = state.value as AddOtpUiState.Form

    @Test
    fun `a link that pass cannot read opens the error screen without the secret`() =
        runTest {
            val invalid = viewModel("otpauth://totp/Acme:alice?secret=1").state.value as AddOtpUiState.Rejected
            assertEquals("invalid otpauth uri", invalid.reason)
            assertEquals(OtpLabel("Acme", "alice"), invalid.label)

            val hotp = viewModel("otpauth://hotp/Example:alice?secret=MY&counter=0").state.value as AddOtpUiState.Rejected
            assertEquals("hotp is not supported", hotp.reason)
            assertFalse(hotp.offerSetUp)
        }

    @Test
    fun `a device with no store asks the user to set up pass first`() =
        runTest {
            every { preferences.remoteUrl } returns flowOf("")

            val rejected = viewModel().state.value as AddOtpUiState.Rejected

            assertEquals("set up pass.android first", rejected.reason)
            assertTrue(rejected.offerSetUp)
        }

    @Test
    fun `the best match fills the path and the other matches are suggestions`() =
        runTest {
            val form = viewModel().form

            assertEquals("dev/github.com/alice", form.path)
            assertEquals(OtpTarget.Existing(github), form.target)
            assertEquals(listOf("dev/github.com/alice-work"), form.otherMatches)
            assertEquals(TargetUnlock.Locked, form.unlock)
            assertFalse(form.canSave)
        }

    @Test
    fun `with no match the path is the default path for a new entry`() =
        runTest {
            val form = viewModel("otpauth://totp/Amazon%20Web%20Services:alice?secret=JBSWY3DPEHPK3PXP").form

            assertEquals("otp/amazon-web-services/alice", form.path)
            assertEquals(OtpTarget.New, form.target)
            assertEquals("pass otp insert otp/amazon-web-services/alice", form.command.parts.joinToString(" ") { it.text })
            assertTrue(form.canSave)
        }

    @Test
    fun `a card or an invalid path cannot take the otp`() =
        runTest {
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
        runTest {
            val target = decrypted("pw\nusername: alice\n")
            coEvery { decryption.decryptForEntryDetail(github, activity) } returns target
            val saved = SavedEntry(decrypted("pw\nusername: alice\n$link\n"), commit)
            coEvery { writer.addOtp(github, any(), link) } returns saved
            val vm = viewModel()

            vm.decrypt(activity)
            runCurrent()
            val unlock = vm.form.unlock as TargetUnlock.Decrypted
            assertEquals("pw", String(unlock.credentials.secret))
            assertEquals(
                "pass otp append dev/github.com/alice",
                vm.form.command.parts
                    .joinToString(" ") { it.text },
            )
            assertEquals(null, vm.form.replacedOtp)

            vm.save()
            runCurrent()

            coVerify { writer.addOtp(github, match<EntryEditSource> { !it.entry.hasOtp }, link) }
            assertEquals(AddOtpUiState.Saved(github, saved), vm.state.value)
        }

    @Test
    fun `an entry with an otp line shows the replace and its force flag`() =
        runTest {
            coEvery { decryption.decryptForEntryDetail(github, activity) } returns
                decrypted("pw\notpauth://totp/GitHub:alice-old?secret=MY\n")
            val vm = viewModel()

            vm.decrypt(activity)
            runCurrent()

            assertEquals("GitHub · alice-old", vm.form.replacedOtp?.name)
            assertEquals(
                "pass otp append -f dev/github.com/alice",
                vm.form.command.parts
                    .joinToString(" ") { it.text },
            )
            assertEquals("replaces the otp line", vm.form.lineSummary)
        }

    @Test
    fun `the replace row names an old line that pass cannot read`() =
        runTest {
            coEvery { decryption.decryptForEntryDetail(github, activity) } returns
                decrypted("pw\notpauth://hotp/Old:bob?secret=MY&counter=0\n")
            val vm = viewModel()

            vm.decrypt(activity)
            runCurrent()

            assertEquals("Old · bob", vm.form.replacedOtp?.name)
        }

    @Test
    fun `another path, a cancelled prompt or the end of the session locks the form`() =
        runTest {
            coEvery { decryption.decryptForEntryDetail(any(), activity) } returns decrypted("pw\n")
            val vm = viewModel()
            vm.decrypt(activity)
            runCurrent()

            vm.updatePath("dev/github.com/alice-work")
            assertEquals(TargetUnlock.Locked, vm.form.unlock)

            vm.decrypt(activity)
            runCurrent()
            session.value = SessionState.Inactive(EndReason.TIMEOUT)
            runCurrent()
            assertEquals(TargetUnlock.Locked, vm.form.unlock)

            session.value = SessionState.Active
            coEvery { decryption.decryptForEntryDetail(any(), activity) } throws BiometricAuthException("cancelled")
            vm.decrypt(activity)
            runCurrent()
            assertEquals(TargetUnlock.Locked, vm.form.unlock)
        }

    @Test
    fun `the decrypted entry locks after a minute as on entry detail`() =
        runTest {
            coEvery { decryption.decryptForEntryDetail(github, activity) } returns decrypted("pw\n")
            val vm = viewModel()
            vm.decrypt(activity)
            runCurrent()

            advanceTimeBy(59_000)
            assertTrue(vm.hasUnexpiredDetails())
            advanceTimeBy(1_001)
            assertEquals(TargetUnlock.Locked, vm.form.unlock)

            vm.decrypt(activity)
            runCurrent()
            elapsed = testScheduler.currentTime + 60_000
            assertFalse(vm.hasUnexpiredDetails())
            vm.refreshLock()
            assertEquals(TargetUnlock.Locked, vm.form.unlock)
        }

    @Test
    fun `a decrypt with no session asks for the passphrase`() =
        runTest {
            coEvery { decryption.decryptForEntryDetail(github, activity) } throws SessionError.NoActiveSession()
            val vm = viewModel()

            vm.decrypt(activity)
            runCurrent()

            assertEquals(TargetUnlock.NeedsSession, vm.form.unlock)
            vm.cancelSession()
            assertEquals(TargetUnlock.Locked, vm.form.unlock)
        }

    @Test
    fun `a save to a new path makes an OTP-only Entry`() =
        runTest {
            val path = "otp/github/alice"
            val created = entry(path)
            val saved = SavedEntry(decrypted("$link\n"), commit)
            coEvery { checker.check(any()) } returns InsertPathCheck.Available
            coEvery { writer.insertOtp(match<EntryPath> { it.value == path }, link) } coAnswers {
                index.value = index.value + created
                saved
            }
            val vm = viewModel()
            vm.updatePath(path)
            assertEquals("1 line · otp only", vm.form.lineSummary)

            vm.save()
            runCurrent()

            assertEquals(AddOtpUiState.Saved(created, saved), vm.state.value)
        }

    @Test
    fun `a failed save shows its message and keeps the form`() =
        runTest {
            coEvery { checker.check(any()) } returns InsertPathCheck.Unavailable("path is already in use")
            val vm = viewModel()
            vm.updatePath("dev/github.com")
            vm.save()
            runCurrent()
            assertEquals("path is already in use", vm.form.error)

            coEvery { checker.check(any()) } returns InsertPathCheck.Available
            coEvery { writer.insertOtp(any(), any()) } throws EntrySaveError("entry changed on disk · check the path and try again")
            vm.save()
            runCurrent()
            assertEquals("entry changed on disk · check the path and try again", vm.form.error)
            assertFalse(vm.form.saving)
            vm.updatePath("otp/github/alice")
            assertSame(null, vm.form.error)
        }
}
