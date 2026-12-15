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
import com.zangetsu101.pass.passstore.EntryPath
import com.zangetsu101.pass.passstore.InsertPathChecker
import com.zangetsu101.pass.passstore.PassEntry
import com.zangetsu101.pass.passstore.PassStore
import com.zangetsu101.pass.passstore.PassStoreImpl
import com.zangetsu101.pass.preferences.AppPreferences
import com.zangetsu101.pass.testing.FakeSessionOperations
import com.zangetsu101.pass.testing.TestPassStore
import com.zangetsu101.pass.testing.testAppPreferences
import com.zangetsu101.pass.testing.testPassStore
import kotlinx.coroutines.CompletableDeferred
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
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import java.io.File
import java.io.IOException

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

    private fun TestScope.viewModel(
        uri: String = LINK,
        savedState: SavedStateHandle = SavedStateHandle(),
        passStore: PassStore = store.passStore,
    ): AddOtpViewModel {
        val vm =
            AddOtpViewModel(
                uri,
                savedState,
                clipboard,
                clock,
                passStore,
                store.writer,
                InsertPathChecker(store.writer::checkInsertPath),
                session,
                preferences,
            )
        runCurrent()
        vm.onLifecycleChanged(resumed = true)
        return vm
    }

    private fun TestScope.decrypted(uri: String = LINK) =
        viewModel(uri).apply {
            decrypt(unlocker)
            runCurrent()
        }

    private val AddOtpViewModel.form get() = state.value as AddOtpUiState.Form

    private val TargetUnlock.decryptedPathAndSecret get() =
        (this as? TargetUnlock.Decrypted)?.let {
            it.path to
                String(it.credentials.secret)
        }

    private val AddOtpUiState.Form.commandText get() = command.parts.joinToString(" ") { it.text }

    @Test
    fun `a link that pass cannot read opens the error screen without the secret`() =
        addOtpTest {
            val invalid = viewModel("otpauth://totp/Acme:alice?secret=1SECRET").state.value as AddOtpUiState.Rejected
            assertEquals("invalid otpauth uri", invalid.reason)
            assertEquals("pass.android cannot read an otp from this link.", invalid.detail)
            assertEquals(OtpLabel("Acme", "alice"), invalid.label)
            assertFalse("1SECRET" in invalid.toString())

            val hotp = viewModel("otpauth://hotp/Example:alice?secret=MYSECRET&counter=0").state.value as AddOtpUiState.Rejected
            assertEquals("hotp is not supported", hotp.reason)
            assertEquals("this link is for a counter-based code. pass.android reads only time-based (totp) codes.", hotp.detail)
            assertFalse(hotp.offerSetUp)
            assertFalse("MYSECRET" in hotp.toString())
        }

    @Test
    fun `a device with no store asks the user to set up pass first`() =
        addOtpTest {
            preferences.setRemoteUrl("")

            val rejected = viewModel().state.value as AddOtpUiState.Rejected

            assertEquals("set up pass.android first", rejected.reason)
            assertEquals(
                "there is no password store on this device yet. import your gpg key and clone your store, then open the link again.",
                rejected.detail,
            )
            assertEquals(OtpLabel("GitHub", "alice"), rejected.label)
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
            assertNull(form.lineSummary)
            assertFalse(form.canSave)
        }

    @Test
    fun `the path from saved state wins over the best match`() =
        addOtpTest {
            val form = viewModel(savedState = SavedStateHandle(mapOf("path" to "otp/github/alice"))).form

            assertEquals("otp/github/alice", form.path)
            assertEquals(OtpTarget.New, form.target)
            assertEquals(emptyList<String>(), form.otherMatches)
        }

    @Test
    fun `a typed path goes to saved state, so a new view model after process death keeps it`() =
        addOtpTest {
            val savedState = SavedStateHandle()
            viewModel(savedState = savedState).updatePath("otp/github/bob")

            assertEquals("otp/github/bob", viewModel(savedState = savedState).form.path)
        }

    @Test
    fun `the path suggestions leave out cards`() =
        addOtpTest {
            val vm = viewModel()

            assertEquals(
                emptyList<String>(),
                vm.pathOptions.value
                    .suggestions(EntryPath("cards/visa/pers"))
                    .map { it.path },
            )
            assertEquals(
                listOf("dev/github.com/alice", "dev/github.com/alice-work"),
                vm.pathOptions.value
                    .suggestions(EntryPath("dev/github.com/ali"))
                    .map { it.path },
            )
        }

    @Test
    fun `an entry that appears in the index at the path becomes the target`() =
        addOtpTest {
            val vm = viewModel()
            vm.updatePath("otp/github/alice")
            assertEquals(OtpTarget.New, vm.form.target)

            store.write("otp/github/alice.gpg", "pw\n")
            store.passStore.buildIndex()
            runCurrent()

            assertEquals("otp/github/alice.gpg", (vm.form.target as OtpTarget.Existing).entry.path)
        }

    @Test
    fun `an empty path shows a placeholder in the command`() =
        addOtpTest {
            val vm = viewModel()

            vm.updatePath("")

            assertEquals(OtpTarget.Empty, vm.form.target)
            assertEquals("pass otp insert …", vm.form.commandText)
            assertFalse(vm.form.canSave)
        }

    @Test
    fun `the form uses the index that the app already has`() =
        addOtpTest {
            store.passStore.buildIndex()
            store.write("dev/github.com/bob.gpg", "pw\n")

            assertEquals(listOf("dev/github.com/alice-work"), viewModel().form.otherMatches)
        }

    @Test
    fun `a store that cannot be read gives the default path for a new entry`() =
        addOtpTest {
            val broken = PassStoreImpl({ throw IOException("no store") }, StandardTestDispatcher(testScheduler))

            val form = viewModel(passStore = broken).form

            assertEquals("otp/github/alice", form.path)
            assertEquals(OtpTarget.New, form.target)
            assertEquals(emptyList<String>(), form.otherMatches)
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
    fun `a decrypt shows the entry and a save appends an OTP Line to make a Password + OTP Entry`() =
        addOtpTest {
            val vm = decrypted()
            val unlock = vm.form.unlock as TargetUnlock.Decrypted
            assertEquals("pw", String(unlock.credentials.secret))
            assertEquals("pass otp append dev/github.com/alice", vm.form.commandText)
            assertNull(vm.form.replacedOtp)
            assertEquals("+ 1 otp line", vm.form.lineSummary)
            assertFalse("pw" in vm.form.toString() || "JBSWY3DPEHPK3PXP" in vm.form.toString())
            assertEquals("pw\nusername: alice\n", store.read(GITHUB))
            assertEquals(emptyList<String>(), store.git.messages)

            vm.save()
            assertTrue(vm.form.saving)
            assertFalse(vm.form.canSave)
            vm.updatePath("otp/github/alice")
            assertEquals("dev/github.com/alice", vm.form.path)
            runCurrent()

            val saved = vm.state.value as AddOtpUiState.Saved
            assertEquals(GITHUB, saved.entry.path)
            assertEquals("pw\nusername: alice\n$LINK\n", store.read(GITHUB))
            assertEquals(listOf("Append OTP secret for dev/github.com/alice."), store.git.messages)
        }

    @Test
    fun `an entry with an OTP Line shows the replace and its force flag`() =
        addOtpTest {
            store.write(GITHUB, "pw\notpauth://totp/GitHub:alice-old?secret=MY\n")

            val vm = decrypted()

            assertEquals("GitHub · alice-old", vm.form.replacedOtp?.name)
            assertEquals("pass otp append -f dev/github.com/alice", vm.form.commandText)
            assertEquals("replaces the otp line", vm.form.lineSummary)
        }

    @Test
    fun `a save that replaces an OTP Line waits for the user to confirm`() =
        addOtpTest {
            val old = "pw\notpauth://totp/GitHub:alice-old?secret=MY\n"
            store.write(GITHUB, old)
            val vm = decrypted()

            vm.confirmReplace()
            vm.save()
            runCurrent()

            assertEquals("GitHub · alice-old", vm.form.replaceToConfirm?.name)
            assertFalse(vm.form.saving)
            assertEquals(old, store.read(GITHUB))
            assertEquals(emptyList<String>(), store.git.messages)

            vm.cancelReplace()
            assertNull(vm.form.replaceToConfirm)
            assertEquals(old, store.read(GITHUB))

            vm.save()
            vm.confirmReplace()
            runCurrent()

            assertEquals("pw\n$LINK\n", store.read(GITHUB))
            assertEquals(listOf("Replace OTP secret for dev/github.com/alice."), store.git.messages)
        }

    @Test
    fun `a lock or another path closes the replace dialog`() =
        addOtpTest {
            store.write(GITHUB, "pw\notpauth://totp/GitHub:alice-old?secret=MY\n")
            val vm = decrypted()
            vm.save()
            assertEquals("GitHub · alice-old", vm.form.replaceToConfirm?.name)
            session.endSession(EndReason.TIMEOUT)
            runCurrent()
            assertEquals(TargetUnlock.Locked, vm.form.unlock)
            vm.confirmReplace()
            runCurrent()
            assertEquals(emptyList<String>(), store.git.messages)

            session.createSession("testpass")
            vm.decrypt(unlocker)
            runCurrent()
            vm.save()
            assertEquals("GitHub · alice-old", vm.form.replaceToConfirm?.name)
            vm.updatePath("otp/github/alice")
            assertEquals(TargetUnlock.Locked, vm.form.unlock)
        }

    @Test
    fun `a confirmation after the minute locks the form and saves nothing`() =
        addOtpTest {
            val old = "pw\notpauth://totp/GitHub:alice-old?secret=MY\n"
            store.write(GITHUB, old)
            val vm = decrypted()
            vm.save()

            elapsed = testScheduler.currentTime + 60_000
            vm.confirmReplace()
            runCurrent()

            assertEquals(TargetUnlock.Locked, vm.form.unlock)
            assertEquals(old, store.read(GITHUB))
            assertEquals(emptyList<String>(), store.git.messages)
        }

    @Test
    fun `a second tap on replace saves once`() =
        addOtpTest {
            store.write(GITHUB, "pw\notpauth://totp/GitHub:alice-old?secret=MY\n")
            val vm = decrypted()
            vm.save()

            vm.confirmReplace()
            vm.confirmReplace()
            runCurrent()

            assertEquals("pw\n$LINK\n", store.read(GITHUB))
            assertEquals(listOf("Replace OTP secret for dev/github.com/alice."), store.git.messages)
        }

    @Test
    fun `the replace row names an old OTP Line that pass cannot read`() =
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
            assertEquals(emptyList<String>(), vm.form.otherMatches)

            vm.decrypt(unlocker)
            runCurrent()
            assertEquals("dev/github.com/alice-work" to "work", vm.form.unlock.decryptedPathAndSecret)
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
            assertEquals("dev/github.com/alice" to "pw", vm.form.unlock.decryptedPathAndSecret)
            advanceTimeBy(2)
            assertEquals(TargetUnlock.Locked, vm.form.unlock)

            vm.decrypt(unlocker)
            runCurrent()
            assertEquals("dev/github.com/alice" to "pw", vm.form.unlock.decryptedPathAndSecret)
            vm.onLifecycleChanged(resumed = false)
            elapsed = testScheduler.currentTime + 60_000
            vm.onLifecycleChanged(resumed = true)
            assertEquals(TargetUnlock.Locked, vm.form.unlock)
        }

    @Test
    fun `a change to the same path keeps the decrypted entry`() =
        addOtpTest {
            val vm = decrypted()

            vm.updatePath("dev/github.com/alice")

            assertEquals("dev/github.com/alice" to "pw", vm.form.unlock.decryptedPathAndSecret)
        }

    @Test
    fun `a second tap on decrypt while it runs starts no second unlock`() =
        addOtpTest {
            val result = CompletableDeferred<DecryptedEntry>()
            var unlocks = 0
            unlockAnswer = {
                unlocks++
                result.await()
            }
            val vm = decrypted()

            vm.decrypt(unlocker)
            runCurrent()
            result.complete(
                store.decrypt(
                    store.passStore.index.value
                        .first { it.path == GITHUB },
                ),
            )
            runCurrent()

            assertEquals(1, unlocks)
            assertEquals("dev/github.com/alice" to "pw", vm.form.unlock.decryptedPathAndSecret)
        }

    @Test
    fun `the reveal toggles show the secret and a field until the minute ends`() =
        addOtpTest {
            val vm = decrypted()

            vm.toggleReveal()
            vm.toggleFieldReveal(0)
            val view = vm.form.decrypted!!.view
            assertTrue(view.secretRevealed)
            assertEquals(setOf(0), view.revealedFields)

            vm.toggleFieldReveal(0)
            assertEquals(
                emptySet<Int>(),
                vm.form.decrypted!!
                    .view.revealedFields,
            )

            elapsed = testScheduler.currentTime + 60_000
            vm.toggleReveal()
            assertEquals(TargetUnlock.Locked, vm.form.unlock)
        }

    @Test
    fun `a decrypt that ends after the path changed is dropped`() =
        addOtpTest {
            val result = CompletableDeferred<DecryptedEntry>()
            unlockAnswer = { result.await() }
            val vm = decrypted()

            vm.updatePath("dev/github.com/alice-work")
            result.complete(
                store.decrypt(
                    store.passStore.index.value
                        .first { it.path == GITHUB },
                ),
            )
            runCurrent()

            assertEquals(TargetUnlock.Locked, vm.form.unlock)
        }

    @Test
    fun `a decrypt that fails shows its message`() =
        addOtpTest {
            unlockAnswer = { throw IllegalStateException("no key for this entry") }
            assertEquals(TargetUnlock.Failed("no key for this entry"), decrypted().form.unlock)

            unlockAnswer = { DecryptedEntry(store.decrypt(it).credentials) }
            assertEquals(TargetUnlock.Failed("couldn't read this entry"), decrypted().form.unlock)

            unlockAnswer = { throw IllegalStateException() }
            assertEquals(TargetUnlock.Failed("decryption failed"), decrypted().form.unlock)
        }

    @ParameterizedTest
    @ValueSource(strings = ["otp/github/alice", "", "dev//alice"])
    fun `a decrypt on a new, empty or invalid path does nothing`(path: String) =
        addOtpTest {
            var unlocks = 0
            unlockAnswer = {
                unlocks++
                store.decrypt(it)
            }
            val vm = viewModel()
            vm.updatePath(path)

            vm.decrypt(unlocker)
            runCurrent()

            assertEquals(TargetUnlock.Locked, vm.form.unlock)
            assertEquals(0, unlocks)
        }

    @Test
    fun `a paused screen hides the decrypted entry until it resumes`() =
        addOtpTest {
            val vm = decrypted()

            vm.onLifecycleChanged(resumed = false)
            assertEquals(TargetUnlock.Locked, vm.form.shownUnlock)

            vm.onLifecycleChanged(resumed = true)
            assertEquals("dev/github.com/alice" to "pw", vm.form.shownUnlock.decryptedPathAndSecret)
        }

    @Test
    fun `copies go to the clipboard with the timeout from the settings`() =
        addOtpTest {
            preferences.setClipboardTimeout(30)
            val vm = decrypted()

            vm.copyCode()
            vm.copySecret()
            vm.copyField(0)
            preferences.setClipboardTimeout(90)
            runCurrent()
            vm.copySecret()

            assertEquals(
                listOf(
                    SecretCopy("otp", "996554", 30_000),
                    SecretCopy("password", "pw", 30_000),
                    SecretCopy("username", "alice", 30_000),
                    SecretCopy("password", "pw", 90_000),
                ),
                clipboard.copies,
            )
        }

    @Test
    fun `the copied hint on the code shows for 1500 ms after the last copy`() =
        addOtpTest {
            val vm = viewModel()

            vm.copyCode()
            assertTrue(vm.form.codeCopied)
            advanceTimeBy(1_000)
            vm.copyCode()
            advanceTimeBy(1_000)
            assertTrue(vm.form.codeCopied)
            advanceTimeBy(501)
            assertFalse(vm.form.codeCopied)
        }

    @Test
    fun `a copy of a field that does not exist copies nothing`() =
        addOtpTest {
            val vm = decrypted()

            vm.copyField(1)

            assertEquals(emptyList<SecretCopy>(), clipboard.copies)
            assertNull(
                vm.form.decrypted!!
                    .view.copied,
            )
        }

    @Test
    fun `an OTP-only Entry has no secret to copy`() =
        addOtpTest {
            store.write(GITHUB, "otpauth://totp/GitHub:old?secret=MY\n")
            val vm = decrypted()

            vm.copySecret()

            assertEquals(emptyList<SecretCopy>(), clipboard.copies)
        }

    @Test
    fun `a copy after the minute locks the form and copies nothing`() =
        addOtpTest {
            val vm = decrypted()
            elapsed = testScheduler.currentTime + 60_000

            vm.copySecret()

            assertEquals(emptyList<SecretCopy>(), clipboard.copies)
            assertEquals(TargetUnlock.Locked, vm.form.unlock)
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
    fun `a save to an entry that changed or went away shows why`() =
        addOtpTest {
            val vm = decrypted()
            store.write(GITHUB, "new pw\n")
            vm.save()
            runCurrent()
            assertEquals("entry changed on disk · decrypt it again", vm.form.error)
            assertFalse(vm.form.saving)

            File(store.root, GITHUB).delete()
            vm.save()
            runCurrent()
            assertEquals("entry no longer exists", vm.form.error)
            assertEquals(emptyList<String>(), store.git.messages)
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

    @Test
    fun `a save before the entry is decrypted does nothing`() =
        addOtpTest {
            val vm = viewModel()

            vm.save()
            runCurrent()

            assertFalse(vm.form.saving)
            assertEquals(TargetUnlock.Locked, vm.form.unlock)
            assertEquals("pw\nusername: alice\n", store.read(GITHUB))
            assertEquals(emptyList<String>(), store.git.messages)
        }

    @Test
    fun `a save that fails with an unexpected error shows a general message`() =
        addOtpTest {
            val vm = decrypted()
            store.git.commitAnswer = { throw IOException("disk is full") }

            vm.save()
            runCurrent()

            assertEquals("couldn't save the otp", vm.form.error)
            assertFalse(vm.form.saving)
            assertEquals(emptyList<String>(), store.git.messages)
        }

    @Test
    fun `a new entry that the store cannot read back shows that the otp was saved`() =
        addOtpTest {
            val otherStore = PassStoreImpl({ File(tempDir, "other") }, StandardTestDispatcher(testScheduler))
            val vm = viewModel(passStore = otherStore)
            vm.updatePath("otp/github/alice")

            vm.save()
            runCurrent()

            assertEquals("otp saved · couldn't open the entry", vm.form.error)
            assertEquals("$LINK\n", store.read("otp/github/alice.gpg"))
            assertEquals(listOf("Add OTP secret for otp/github/alice to store."), store.git.messages)
        }

    private companion object {
        const val LINK = "otpauth://totp/GitHub:alice?secret=JBSWY3DPEHPK3PXP&issuer=GitHub"
        const val GITHUB = "dev/github.com/alice.gpg"
    }
}
