// SPDX-License-Identifier: GPL-3.0-or-later
package com.zangetsu101.pass.preferences

import com.zangetsu101.pass.testing.foregroundScope
import com.zangetsu101.pass.testing.testAppPreferences
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

@OptIn(ExperimentalCoroutinesApi::class)
class AppPreferencesTest {
    @TempDir lateinit var tempDir: File

    private val directory get() = File(tempDir, "prefs")
    private val freshDirectory get() = File(tempDir, "fresh")

    @Test
    fun `the session timeout is 5 minutes by default`() =
        runTest {
            assertEquals(5, testAppPreferences(directory).sessionTimeoutMinutes.first())
        }

    @Test
    fun `the clipboard timeout is 45 seconds by default`() =
        runTest {
            assertEquals(45, testAppPreferences(directory).clipboardTimeoutSeconds.first())
        }

    @Test
    fun `the default view is the tree by default`() =
        runTest {
            assertEquals(true, testAppPreferences(directory).defaultViewTree.first())
        }

    @Test
    fun `each value is read back after the app opens the file again`() =
        runTest {
            val firstProcess = foregroundScope()
            testAppPreferences(directory, scope = firstProcess).writeEveryValue()
            firstProcess.cancel()
            advanceUntilIdle()

            val prefs = testAppPreferences(directory)

            assertEquals(
                listOf(
                    "https://git.example.com/repo.git",
                    30,
                    "ssh-ed25519 AAAAC3NzaC1lZDI1NTE5AAAA test@host",
                    "gpg_auth_subkey",
                    true,
                    10,
                    false,
                    1_700_000_000_000L,
                    "nightly",
                    1_700_000_100_000L,
                    26112800L,
                    "{}",
                    1_700_000_200_000L,
                ),
                prefs.snapshot(),
            )
        }

    @Test
    fun `clearRemoteUrl makes the remote url the same as in new preferences`() =
        runTest {
            val prefs = testAppPreferences(directory)
            prefs.setRemoteUrl("https://git.example.com/repo.git")

            prefs.clearRemoteUrl()

            assertEquals(testAppPreferences(freshDirectory).remoteUrl.first(), prefs.remoteUrl.first())
        }

    @Test
    fun `clearAll makes every value the same as in new preferences`() =
        runTest {
            val prefs = testAppPreferences(directory)
            prefs.writeEveryValue()

            prefs.clearAll()

            assertEquals(testAppPreferences(freshDirectory).snapshot(), prefs.snapshot())
        }

    @Test
    fun `a new update channel forgets the result of the last check`() =
        runTest {
            val prefs = testAppPreferences(directory)
            prefs.setUpdateCheckResult(1_700_000_000_000L, "{}")
            prefs.setDismissedUpdateVersionCode(26112800)

            prefs.setUpdateChannel("nightly")

            assertEquals("nightly", prefs.updateChannel.first())
            assertEquals(0L, prefs.lastUpdateCheckEpochMs.first())
            assertNull(prefs.knownUpdateJson.first())
            assertEquals(26112800L, prefs.dismissedUpdateVersionCode.first())
        }

    @Test
    fun `a check without an update removes the known release`() =
        runTest {
            val prefs = testAppPreferences(directory)
            prefs.setUpdateCheckResult(1L, "{}")

            prefs.setUpdateCheckResult(2L, null)

            assertEquals(2L, prefs.lastUpdateCheckEpochMs.first())
            assertNull(prefs.knownUpdateJson.first())
        }

    private suspend fun AppPreferences.writeEveryValue() {
        setRemoteUrl("https://git.example.com/repo.git")
        setSessionTimeout(30)
        setSshPublicKey("ssh-ed25519 AAAAC3NzaC1lZDI1NTE5AAAA test@host")
        setSshKeySource("gpg_auth_subkey")
        setGpgImported(true)
        setClipboardTimeout(10)
        setDefaultViewTree(false)
        setSessionLastTouched(1_700_000_000_000L)
        setUpdateChannel("nightly")
        setUpdateCheckResult(1_700_000_100_000L, "{}")
        setDismissedUpdateVersionCode(26112800)
        setLastSyncEpochMs(1_700_000_200_000L)
    }

    private suspend fun AppPreferences.snapshot(): List<Any?> =
        listOf(
            remoteUrl.first(),
            sessionTimeoutMinutes.first(),
            sshPublicKey.first(),
            sshKeySource.first(),
            gpgImported.first(),
            clipboardTimeoutSeconds.first(),
            defaultViewTree.first(),
            sessionLastTouched.first(),
            updateChannel.first(),
            lastUpdateCheckEpochMs.first(),
            dismissedUpdateVersionCode.first(),
            knownUpdateJson.first(),
            lastSyncEpochMs.first(),
        )
}
