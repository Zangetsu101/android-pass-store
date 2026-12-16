// SPDX-License-Identifier: GPL-3.0-or-later
package com.zangetsu101.pass.browser.unlock

import com.zangetsu101.pass.browser.platform.EntryUnlocker
import com.zangetsu101.pass.browser.platform.FakeBrowserClock
import com.zangetsu101.pass.browser.platform.FakeSecretClipboard
import com.zangetsu101.pass.browser.platform.SecretCopy
import com.zangetsu101.pass.decryption.DecryptedEntry
import com.zangetsu101.pass.decryption.DecryptionError
import com.zangetsu101.pass.keymanagement.session.BiometricAuthException
import com.zangetsu101.pass.keymanagement.session.EndReason
import com.zangetsu101.pass.keymanagement.session.SessionError
import com.zangetsu101.pass.keymanagement.session.SessionState
import com.zangetsu101.pass.passstore.EntryText
import com.zangetsu101.pass.passstore.PassEntry
import com.zangetsu101.pass.testing.FakeSessionOperations
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import java.io.File

@OptIn(ExperimentalCoroutinesApi::class)
class EntryUnlockTest {
    private val testDispatcher = StandardTestDispatcher()
    private val session = FakeSessionOperations()
    private val clipboard = FakeSecretClipboard()
    private val clipboardTimeout = MutableStateFlow(45)
    private var elapsed: Long? = null
    private val clock = FakeBrowserClock(elapsed = { elapsed ?: testDispatcher.scheduler.currentTime })

    private val entryA = PassEntry("example.com/alice.gpg", "example.com", "alice", File("example.com/alice.gpg"))
    private val entryB = PassEntry("example.com/bob.gpg", "example.com", "bob", File("example.com/bob.gpg"))
    private val card = PassEntry("cards/visa.gpg", null, "visa", File("cards/visa.gpg"), isCard = true)
    private val decryptedA = decrypted(entryA, "p4ssw0rd\nprivate notes\nusername: alice\npin: 4821\ncvv: 123")
    private val decryptedB = decrypted(entryB, "other-pw\n")

    private fun decrypted(
        entry: PassEntry,
        plaintext: String,
    ) = DecryptedEntry(entry, EntryText.read(plaintext), byteArrayOf(1, 2, 3))

    private fun TestScope.createUnlock(
        resumed: Boolean = true,
        onLock: () -> Unit = {},
    ) = EntryUnlock(
        scope = backgroundScope,
        clock = clock,
        sessionOperations = session,
        clipboard = clipboard,
        clipboardTimeoutSeconds = clipboardTimeout,
        onLock = onLock,
    ).apply {
        if (resumed) onLifecycleChanged(resumed = true)
    }

    @Test
    fun `a successful decrypt holds the entry and carries its path`() =
        runTest(testDispatcher) {
            val unlock = createUnlock()
            val unlocker = EntryUnlocker { decryptedA }

            unlock.decrypt(entryA, unlocker)
            assertEquals(UnlockState.Decrypting, unlock.state.value)
            runCurrent()

            assertEquals(UnlockState.Decrypted(decryptedA), unlock.state.value)
            assertEquals("Decrypted(${entryA.path})", unlock.state.value.toString())
            assertFalse("p4ssw0rd" in unlock.state.value.toString() || "private notes" in unlock.state.value.toString())
        }

    @Test
    fun `a cancelled biometric prompt returns to idle`() =
        runTest(testDispatcher) {
            val unlock = createUnlock()
            val unlocker = EntryUnlocker { throw BiometricAuthException("cancelled") }

            unlock.decrypt(entryA, unlocker)
            runCurrent()

            assertEquals(UnlockState.Idle, unlock.state.value)
        }

    @Test
    fun `a decrypt with no active session emits needs session and lock clears it`() =
        runTest(testDispatcher) {
            val unlock = createUnlock()
            val unlocker = EntryUnlocker { throw SessionError.NoActiveSession() }

            unlock.decrypt(entryA, unlocker)
            runCurrent()

            assertEquals(UnlockState.NeedsSession, unlock.state.value)
            unlock.lock()
            assertEquals(UnlockState.Idle, unlock.state.value)
        }

    @Test
    fun `a decryption error shows its message`() =
        runTest(testDispatcher) {
            val unlock = createUnlock()
            val unlocker = EntryUnlocker { throw DecryptionError("Bad key") }

            unlock.decrypt(entryA, unlocker)
            runCurrent()

            assertEquals(UnlockState.Failed("Bad key"), unlock.state.value)
        }

    @Test
    fun `a second decrypt for the same entry while decrypting starts no second unlock`() =
        runTest(testDispatcher) {
            var calls = 0
            val result = CompletableDeferred<DecryptedEntry>()
            val unlocker =
                EntryUnlocker {
                    calls++
                    result.await()
                }
            val unlock = createUnlock()

            unlock.decrypt(entryA, unlocker)
            unlock.decrypt(entryA, unlocker)
            runCurrent()
            result.complete(decryptedA)
            runCurrent()

            assertEquals(1, calls)
            assertEquals(UnlockState.Decrypted(decryptedA), unlock.state.value)
        }

    @Test
    fun `a late decrypt result after lock cannot repopulate the entry`() =
        runTest(testDispatcher) {
            val unlocker =
                EntryUnlocker {
                    withContext(NonCancellable) {
                        delay(1_000)
                        decryptedA
                    }
                }
            val unlock = createUnlock()

            unlock.decrypt(entryA, unlocker)
            runCurrent()
            unlock.lock()
            advanceTimeBy(1_000)
            runCurrent()

            assertEquals(UnlockState.Idle, unlock.state.value)
        }

    @Test
    fun `a decrypt for another entry cancels the first and drops its late result`() =
        runTest(testDispatcher) {
            val resultA = CompletableDeferred<DecryptedEntry>()
            val resultB = CompletableDeferred<DecryptedEntry>()
            val unlocker =
                EntryUnlocker { entry ->
                    if (entry.path == entryA.path) {
                        withContext(NonCancellable) { resultA.await() }
                    } else {
                        resultB.await()
                    }
                }
            val unlock = createUnlock()

            unlock.decrypt(entryA, unlocker)
            runCurrent()
            unlock.decrypt(entryB, unlocker)
            runCurrent()
            resultA.complete(decryptedA)
            runCurrent()
            assertEquals(UnlockState.Decrypting, unlock.state.value)

            resultB.complete(decryptedB)
            runCurrent()
            assertEquals(UnlockState.Decrypted(decryptedB), unlock.state.value)
        }

    @Test
    fun `a late decrypt failure after lock or switching entries is ignored`() =
        runTest(testDispatcher) {
            val failAfterLock = CompletableDeferred<Unit>()
            val unlock = createUnlock()

            unlock.decrypt(
                entryA,
                EntryUnlocker {
                    withContext(NonCancellable) {
                        failAfterLock.await()
                        throw DecryptionError("stale error")
                    }
                },
            )
            runCurrent()
            unlock.lock()
            failAfterLock.complete(Unit)
            runCurrent()
            assertEquals(UnlockState.Idle, unlock.state.value)

            val failAfterSwitch = CompletableDeferred<Unit>()
            val resultB = CompletableDeferred<DecryptedEntry>()
            unlock.decrypt(
                entryA,
                EntryUnlocker {
                    withContext(NonCancellable) {
                        failAfterSwitch.await()
                        throw SessionError.NoActiveSession()
                    }
                },
            )
            runCurrent()
            unlock.decrypt(entryB, EntryUnlocker { resultB.await() })
            runCurrent()
            failAfterSwitch.complete(Unit)
            runCurrent()
            assertEquals(UnlockState.Decrypting, unlock.state.value)
        }

    @Test
    fun `onLock runs on explicit lock, session end, auto-lock, and deep-sleep resume`() =
        runTest(testDispatcher) {
            var locks = 0
            elapsed = 0L
            val unlock = createUnlock(onLock = { locks++ })
            val unlocker = EntryUnlocker { decryptedA }

            unlock.decrypt(entryA, unlocker)
            runCurrent()
            unlock.lock()
            assertEquals(1, locks)

            unlock.decrypt(entryA, unlocker)
            runCurrent()
            session.endSession(EndReason.TIMEOUT)
            runCurrent()
            assertEquals(2, locks)

            session.createSession("testpass")
            unlock.decrypt(entryA, unlocker)
            runCurrent()
            unlock.onLifecycleChanged(resumed = false)
            elapsed = 60_000L
            unlock.onLifecycleChanged(resumed = true)
            assertEquals(3, locks)

            elapsed = null
            unlock.decrypt(entryA, unlocker)
            runCurrent()
            advanceTimeBy(60_000)
            runCurrent()
            assertEquals(4, locks)
        }

    @Test
    fun `entry auto-locks sixty seconds after decryption without ending the session`() =
        runTest(testDispatcher) {
            val unlock = createUnlock()
            unlock.decrypt(entryA, EntryUnlocker { decryptedA })
            runCurrent()

            advanceTimeBy(59_999)
            assertEquals(UnlockState.Decrypted(decryptedA), unlock.state.value)
            advanceTimeBy(1)
            runCurrent()

            assertEquals(UnlockState.Idle, unlock.state.value)
            assertEquals(SessionState.Active, session.sessionState.value)
        }

    @Test
    fun `deadline starts on decryption completion and reveal or copy never extends it`() =
        runTest(testDispatcher) {
            val unlock = createUnlock()
            unlock.decrypt(
                entryA,
                EntryUnlocker {
                    delay(10_000)
                    decryptedA
                },
            )
            runCurrent()
            advanceTimeBy(10_000)
            runCurrent()

            advanceTimeBy(50_000)
            unlock.toggleReveal()
            unlock.copySecret("password")
            advanceTimeBy(9_999)
            assertEquals(
                UnlockState.Decrypted(decryptedA, secretRevealed = true, copied = Copied.Secret),
                unlock.state.value,
            )
            advanceTimeBy(1)
            runCurrent()

            assertEquals(UnlockState.Idle, unlock.state.value)
        }

    @Test
    fun `any end of the session locks the entry even while paused`() =
        runTest(testDispatcher) {
            val unlock = createUnlock()
            val unlocker = EntryUnlocker { decryptedA }

            unlock.decrypt(entryA, unlocker)
            runCurrent()
            session.endSession(EndReason.TIMEOUT)
            runCurrent()
            assertEquals(UnlockState.Idle, unlock.state.value)

            session.createSession("testpass")
            unlock.decrypt(entryA, unlocker)
            runCurrent()
            unlock.onLifecycleChanged(resumed = false)
            session.endSession(EndReason.MANUAL)
            runCurrent()
            unlock.onLifecycleChanged(resumed = true)
            assertEquals(UnlockState.Idle, unlock.state.value)
        }

    @Test
    fun `a paused screen hides the entry and resumes before the deadline without re-decrypting`() =
        runTest(testDispatcher) {
            var calls = 0
            val unlocker =
                EntryUnlocker {
                    calls++
                    decryptedA
                }
            elapsed = 0L
            val unlock = createUnlock()
            unlock.decrypt(entryA, unlocker)
            runCurrent()
            unlock.toggleReveal()

            unlock.onLifecycleChanged(resumed = false)
            assertEquals(UnlockState.Idle, unlock.state.value)

            elapsed = 59_999L
            unlock.onLifecycleChanged(resumed = true)
            assertEquals(UnlockState.Decrypted(decryptedA, secretRevealed = true), unlock.state.value)
            assertEquals(1, calls)
        }

    @Test
    fun `a resume after the deadline in deep sleep never emits the entry`() =
        runTest(testDispatcher) {
            elapsed = 0L
            val unlock = createUnlock()
            val states = mutableListOf<UnlockState>()
            backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { unlock.state.collect { states += it } }
            unlock.decrypt(entryA, EntryUnlocker { decryptedA })
            runCurrent()
            unlock.onLifecycleChanged(resumed = false)
            states.clear()

            elapsed = 60_000L
            unlock.onLifecycleChanged(resumed = true)

            assertEquals(emptyList<UnlockState>(), states)
            assertEquals(UnlockState.Idle, unlock.state.value)
        }

    @Test
    fun `an entry decrypted while paused shows only after resume`() =
        runTest(testDispatcher) {
            val unlock = createUnlock()
            unlock.decrypt(entryA, EntryUnlocker { decryptedA })
            unlock.onLifecycleChanged(resumed = false)
            runCurrent()
            assertEquals(UnlockState.Idle, unlock.state.value)

            unlock.onLifecycleChanged(resumed = true)
            assertEquals(UnlockState.Decrypted(decryptedA), unlock.state.value)
        }

    @Test
    fun `reveal toggles show and hide the secret and individual fields`() =
        runTest(testDispatcher) {
            val unlock = createUnlock()
            unlock.decrypt(entryA, EntryUnlocker { decryptedA })
            runCurrent()

            unlock.toggleReveal()
            unlock.toggleField(1)
            unlock.toggleField(2)
            val state = unlock.state.value as UnlockState.Decrypted
            assertTrue(state.secretRevealed)
            assertEquals(setOf(1, 2), state.revealedFields)

            unlock.toggleReveal()
            unlock.toggleField(1)
            val updated = unlock.state.value as UnlockState.Decrypted
            assertFalse(updated.secretRevealed)
            assertEquals(setOf(2), updated.revealedFields)
        }

    @Test
    fun `copy sends secret or field to clipboard with configured timeout and marks only the latest`() =
        runTest(testDispatcher) {
            clipboardTimeout.value = 12
            val unlock = createUnlock()
            unlock.decrypt(entryA, EntryUnlocker { decryptedA })
            runCurrent()

            unlock.copySecret("password")
            assertEquals(Copied.Secret, (unlock.state.value as UnlockState.Decrypted).copied)

            unlock.copyField(1)
            assertEquals(Copied.Field(1), (unlock.state.value as UnlockState.Decrypted).copied)
            assertEquals(
                listOf(SecretCopy("password", "p4ssw0rd", 12_000L), SecretCopy("pin", "4821", 12_000L)),
                clipboard.copies,
            )

            advanceTimeBy(12_000)
            runCurrent()
            assertNull((unlock.state.value as UnlockState.Decrypted).copied)
        }

    @ParameterizedTest(name = "{0} s timeout, {1} ms later")
    @CsvSource("10, 9999", "30, 29999")
    fun `copied mark stays until the clipboard timeout ends`(
        timeoutSeconds: Int,
        elapsedMillis: Long,
    ) = runTest(testDispatcher) {
        clipboardTimeout.value = timeoutSeconds
        val unlock = createUnlock()
        unlock.decrypt(entryA, EntryUnlocker { decryptedA })
        runCurrent()

        unlock.copySecret("password")
        advanceTimeBy(elapsedMillis)
        runCurrent()

        assertEquals(Copied.Secret, (unlock.state.value as UnlockState.Decrypted).copied)
    }

    @ParameterizedTest(name = "{0} s timeout, {1} ms later")
    @CsvSource("10, 10000", "10, 10001", "30, 30000", "30, 30001")
    fun `copied mark clears when the clipboard timeout ends`(
        timeoutSeconds: Int,
        elapsedMillis: Long,
    ) = runTest(testDispatcher) {
        clipboardTimeout.value = timeoutSeconds
        val unlock = createUnlock()
        unlock.decrypt(entryA, EntryUnlocker { decryptedA })
        runCurrent()

        unlock.copySecret("password")
        advanceTimeBy(elapsedMillis)
        runCurrent()

        assertNull((unlock.state.value as UnlockState.Decrypted).copied)
    }

    @Test
    fun `clearCopied removes the copied mark immediately and cancels its timer`() =
        runTest(testDispatcher) {
            clipboardTimeout.value = 10
            val unlock = createUnlock()
            unlock.decrypt(entryA, EntryUnlocker { decryptedA })
            runCurrent()

            unlock.copySecret("password")
            assertEquals(Copied.Secret, (unlock.state.value as UnlockState.Decrypted).copied)
            advanceTimeBy(5_000)

            unlock.clearCopied()
            assertNull((unlock.state.value as UnlockState.Decrypted).copied)

            unlock.copySecret("password")
            advanceTimeBy(5_000)
            runCurrent()
            assertEquals(Copied.Secret, (unlock.state.value as UnlockState.Decrypted).copied)

            advanceTimeBy(5_000)
            runCurrent()
            assertNull((unlock.state.value as UnlockState.Decrypted).copied)
        }

    @Test
    fun `decrypting an already unlocked entry skips before the deadline and re-decrypts at it`() =
        runTest(testDispatcher) {
            var calls = 0
            val unlocker =
                EntryUnlocker {
                    calls++
                    decryptedA
                }
            elapsed = 0L
            val unlock = createUnlock()

            unlock.decrypt(entryA, unlocker)
            runCurrent()
            assertEquals(1, calls)

            elapsed = 59_999L
            unlock.decrypt(entryA, unlocker)
            runCurrent()
            assertEquals(1, calls)

            elapsed = 60_000L
            unlock.decrypt(entryA, unlocker)
            runCurrent()
            assertEquals(2, calls)
            assertEquals(UnlockState.Decrypted(decryptedA), unlock.state.value)
        }

    @Test
    fun `empty secret copies nothing and actions after the deadline lock without copying`() =
        runTest(testDispatcher) {
            val emptySecret = decrypted(entryA, "\nprivate notes\n")
            val unlock = createUnlock()
            unlock.decrypt(entryA, EntryUnlocker { emptySecret })
            runCurrent()
            unlock.copySecret("password")
            assertTrue(clipboard.copies.isEmpty())

            unlock.lock()
            unlock.decrypt(entryA, EntryUnlocker { decryptedA })
            runCurrent()
            elapsed = 60_000L
            unlock.copySecret("password")
            unlock.toggleReveal()
            assertEquals(UnlockState.Idle, unlock.state.value)
            assertTrue(clipboard.copies.isEmpty())
        }

    @Test
    fun `the decrypted entry is available while unlocked and cleared on lock, deadline, or session end`() =
        runTest(testDispatcher) {
            elapsed = 0L
            val unlock = createUnlock()
            val unlocker = EntryUnlocker { decryptedA }
            assertNull(unlock.decrypted())

            unlock.decrypt(entryA, unlocker)
            runCurrent()
            val source = checkNotNull(unlock.decrypted()).source
            assertEquals("p4ssw0rd", source.text.secret)
            assertEquals("private notes\nusername: alice\npin: 4821\ncvv: 123", source.text.notes)
            assertArrayEquals(byteArrayOf(1, 2, 3), source.ciphertextDigest)

            unlock.lock()
            assertNull(unlock.decrypted())

            unlock.decrypt(entryA, unlocker)
            runCurrent()
            elapsed = 60_000L
            assertNull(unlock.decrypted())
            assertEquals(UnlockState.Idle, unlock.state.value)

            elapsed = 0L
            unlock.decrypt(entryA, unlocker)
            runCurrent()
            session.endSession(EndReason.TIMEOUT)
            runCurrent()
            assertNull(unlock.decrypted())
        }

    @Test
    fun `a copy of a card number written with spaces gives the digits`() =
        runTest(testDispatcher) {
            val unlock = createUnlock()
            unlock.decrypt(card, EntryUnlocker { decrypted(card, "4532 0151 1283 0366\ncvv: 123\n") })
            runCurrent()

            unlock.copySecret("card number")

            assertEquals("4532015112830366", clipboard.copies.single().value)
        }

    @Test
    fun `a copy of a card with text on line 1 gives the text as written`() =
        runTest(testDispatcher) {
            val unlock = createUnlock()
            unlock.decrypt(card, EntryUnlocker { decrypted(card, "see the notes\ncvv: 123\n") })
            runCurrent()

            unlock.copySecret("card number")

            assertEquals("see the notes", clipboard.copies.single().value)
        }
}
