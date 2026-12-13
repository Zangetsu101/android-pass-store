// SPDX-License-Identifier: GPL-3.0-or-later
package com.zangetsu101.pass.passstore

import com.zangetsu101.pass.decryption.EditableEntry
import com.zangetsu101.pass.decryption.EntryEditSource
import com.zangetsu101.pass.decryption.ciphertextDigest
import com.zangetsu101.pass.testing.TestPassStore
import com.zangetsu101.pass.testing.testPassStore
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import java.io.File
import java.io.IOException

@OptIn(ExperimentalCoroutinesApi::class)
class EntryWriterTest {
    @TempDir lateinit var tempDir: File

    private lateinit var store: TestPassStore
    private val pushFailures = mutableListOf<Unit>()

    private fun writerTest(body: suspend TestScope.() -> Unit) =
        runTest {
            store = testPassStore(tempDir)
            backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { store.writer.pushFailures.collect { pushFailures += it } }
            body()
        }

    @Test
    fun `a failed push after a save reports a failure and keeps the saved entry`() =
        writerTest {
            val entry = store.write(ALICE, "old\nlogin: alice\n")
            val source = EntryEditSource(EditableEntry("old\nlogin: alice\n"), entry.encryptedFile.readBytes().ciphertextDigest())
            store.git.pushAnswer = { throw IOException("read-only remote") }

            store.writer.save(entry, source, "new", "login: alice", PasswordSource.Given)
            advanceUntilIdle()

            assertEquals(1, pushFailures.size)
            assertEquals("new\nlogin: alice\n", store.read(ALICE))
        }

    @Test
    fun `a failed push after an insert or a delete is not reported`() =
        writerTest {
            val alice = store.write(ALICE, "old\n")
            var pushes = 0
            store.git.pushAnswer = {
                pushes++
                throw IOException("read-only remote")
            }

            store.writer.insert(EntryPath("web/gitlab.com/bob"), null, "new", "", PasswordSource.Given)
            store.writer.delete(alice, alice.encryptedFile.readBytes().ciphertextDigest())
            advanceUntilIdle()

            assertEquals(2, pushes)
            assertEquals(emptyList<Unit>(), pushFailures)
            assertEquals("new\n", store.read("web/gitlab.com/bob.gpg"))
            assertFalse(store.exists(ALICE))
        }

    @ParameterizedTest
    @ValueSource(strings = ["", "   ", "two words", "tab\tinside"])
    fun `an insert of an empty password or a password with a space is rejected`(secret: String) =
        writerTest {
            val failure = runCatching { store.writer.insert(EntryPath("web/gitlab.com/bob"), null, secret, "", PasswordSource.Given) }

            assertEquals("enter a password", failure.exceptionOrNull()?.message)
            assertFalse(store.exists("web/gitlab.com/bob.gpg"))
        }

    @Test
    fun `a delete with the digest of an older version keeps the entry`() =
        writerTest {
            val alice = store.write(ALICE, "old\n")

            val failure = runCatching { store.writer.delete(alice, "older".toByteArray().ciphertextDigest()) }

            assertEquals("entry changed on disk · reopen it to delete", failure.exceptionOrNull()?.message)
            assertEquals("old\n", store.read(ALICE))
        }

    @Test
    fun `the insert path check finds a free path, an existing entry and a case clash in the store`() =
        writerTest {
            store.write(ALICE, "old\n")

            val free = store.writer.checkInsertPath(EntryPath("web/github.com/bob"))
            val existing = store.writer.checkInsertPath(EntryPath("web/github.com/alice"))
            val caseClash = store.writer.checkInsertPath(EntryPath("web/GitHub.com/bob"))

            assertEquals(InsertPathCheck.Available, free)
            assertArrayEquals(
                File(store.root, ALICE).readBytes().ciphertextDigest(),
                assertInstanceOf(InsertPathCheck.Existing::class.java, existing).digest,
            )
            assertEquals(
                "\"GitHub.com\" conflicts with \"github.com\" on windows",
                assertInstanceOf(InsertPathCheck.Unavailable::class.java, caseClash).message,
            )
        }

    private companion object {
        const val ALICE = "web/github.com/alice.gpg"
    }
}
