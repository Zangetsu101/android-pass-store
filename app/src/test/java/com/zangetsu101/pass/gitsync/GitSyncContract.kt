// SPDX-License-Identifier: GPL-3.0-or-later
package com.zangetsu101.pass.gitsync

import kotlinx.coroutines.test.runTest
import org.eclipse.jgit.lib.PersonIdent
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * The commit behavior that the browser tests take from `FakeGitSync`.
 * Each subclass gives a working copy at [root] with [TRACKED] committed as [SEED].
 */
abstract class GitSyncContract {
    protected abstract val git: GitSync
    protected abstract val root: File

    private val author = PersonIdent("Alice Example", "alice@example.com")

    @Test
    fun `an insert at a new path gets no original and writes the ciphertext`() =
        runTest {
            var original: ByteArray? = byteArrayOf()

            val commit =
                git.commitInsert("dev/new.gpg", "add") { _, bytes ->
                    original = bytes
                    EncryptedEdit("new".toByteArray(), author)
                }

            assertNull(original)
            assertEquals("new", File(root, "dev/new.gpg").readText())
            assertEquals(commit, git.lastCommitForFile("dev/new.gpg"))
        }

    @Test
    fun `an insert at a tracked path gets the bytes of the file`() =
        runTest {
            var original: ByteArray? = null

            git.commitInsert(TRACKED, "replace") { _, bytes ->
                original = bytes
                EncryptedEdit("replaced".toByteArray(), author)
            }

            assertArrayEquals(SEED.toByteArray(), original)
            assertEquals("replaced", File(root, TRACKED).readText())
        }

    @Test
    fun `an edit gets the bytes of the file in the canonical root and replaces them`() =
        runTest {
            var preparedRoot: File? = null
            var original: ByteArray? = null

            val commit =
                git.commitEdit(TRACKED, "edit") { prepareRoot, bytes ->
                    preparedRoot = prepareRoot
                    original = bytes
                    EncryptedEdit("edited".toByteArray(), author)
                }

            assertEquals(root.canonicalFile, preparedRoot)
            assertArrayEquals(SEED.toByteArray(), original)
            assertEquals("edited", File(root, TRACKED).readText())
            assertEquals(commit, git.lastCommitForFile(TRACKED))
        }

    @Test
    fun `a delete gets the bytes of the file and removes the empty folders`() =
        runTest {
            var original: ByteArray? = null

            val commit =
                git.commitDelete(TRACKED, "remove") { bytes ->
                    original = bytes
                    author
                }

            assertArrayEquals(SEED.toByteArray(), original)
            assertFalse(File(root, "web").exists())
            assertEquals(commit, git.lastCommitForFile(TRACKED))
        }

    @Test
    fun `a failed prepare keeps the file and its last commit`() =
        runTest {
            val before = git.lastCommitForFile(TRACKED)

            val failure = runCatching { git.commitEdit(TRACKED, "edit") { _, _ -> throw IllegalStateException("stale") } }

            assertEquals("stale", failure.exceptionOrNull()?.message)
            assertEquals(SEED, File(root, TRACKED).readText())
            assertEquals(before, git.lastCommitForFile(TRACKED))
        }

    @Test
    fun `an edit of a missing entry is rejected`() =
        runTest {
            val failure = runCatching { git.commitEdit("web/missing.gpg", "edit") { _, _ -> EncryptedEdit(byteArrayOf(), author) } }

            assertEquals(SyncError.EditRejected("entry no longer exists"), failure.exceptionOrNull())
        }

    @Test
    fun `a path outside the store is rejected`() =
        runTest {
            val failure = runCatching { git.commitInsert("../outside.gpg", "add") { _, _ -> EncryptedEdit(byteArrayOf(), author) } }

            assertEquals(SyncError.EditRejected("invalid entry path"), failure.exceptionOrNull())
        }

    @Test
    fun `a path that is not an entry file is rejected`() =
        runTest {
            val failure = runCatching { git.commitInsert("dev/notes.txt", "add") { _, _ -> EncryptedEdit(byteArrayOf(), author) } }

            assertEquals(SyncError.EditRejected("invalid entry path"), failure.exceptionOrNull())
        }

    @Test
    fun `an insert at a tracked path with no file is rejected`() =
        runTest {
            File(root, TRACKED).delete()

            val failure = runCatching { git.commitInsert(TRACKED, "add") { _, _ -> EncryptedEdit(byteArrayOf(), author) } }

            assertEquals(SyncError.EditRejected("entry no longer exists"), failure.exceptionOrNull())
        }

    @Test
    fun `each commit has its own id`() =
        runTest {
            val first = git.commitInsert("a.gpg", "add a") { _, _ -> EncryptedEdit("a".toByteArray(), author) }
            val second = git.commitInsert("b.gpg", "add b") { _, _ -> EncryptedEdit("b".toByteArray(), author) }

            assertNotEquals(first.commitHash, second.commitHash)
        }

    @Test
    fun `a tracked file has a last commit and a path with no commit has none`() =
        runTest {
            assertNotNull(git.lastCommitForFile(TRACKED))
            assertNull(git.lastCommitForFile("never/committed.gpg"))
        }

    @Test
    fun `an insert over a file that git does not track is rejected`() =
        runTest {
            File(root, UNTRACKED).writeText("untracked")

            val failure = runCatching { git.commitInsert(UNTRACKED, "add") { _, _ -> EncryptedEdit(byteArrayOf(), author) } }

            assertEquals(SyncError.EditRejected("path is already in use or is not tracked"), failure.exceptionOrNull())
            assertEquals("untracked", File(root, UNTRACKED).readText())
        }

    @Test
    fun `an edit of a file that git does not track is rejected`() =
        runTest {
            File(root, UNTRACKED).writeText("untracked")

            val failure = runCatching { git.commitEdit(UNTRACKED, "edit") { _, _ -> EncryptedEdit(byteArrayOf(), author) } }

            assertEquals(SyncError.EditRejected("path is already in use or is not tracked"), failure.exceptionOrNull())
        }

    @Test
    fun `a failed prepare of a delete keeps the file`() =
        runTest {
            val failure = runCatching { git.commitDelete(TRACKED, "remove") { throw IllegalStateException("stale") } }

            assertEquals("stale", failure.exceptionOrNull()?.message)
            assertEquals(SEED, File(root, TRACKED).readText())
        }

    companion object {
        const val TRACKED = "web/github.com/alice.gpg"
        const val SEED = "seed"
        const val UNTRACKED = "untracked.gpg"
    }
}
