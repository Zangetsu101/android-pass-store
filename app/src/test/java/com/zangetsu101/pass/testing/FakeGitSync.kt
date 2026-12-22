// SPDX-License-Identifier: GPL-3.0-or-later
package com.zangetsu101.pass.testing

import com.zangetsu101.pass.gitsync.EncryptedEdit
import com.zangetsu101.pass.gitsync.FileCommitInfo
import com.zangetsu101.pass.gitsync.GitSync
import com.zangetsu101.pass.gitsync.SyncError
import com.zangetsu101.pass.gitsync.SyncResult
import com.zangetsu101.pass.gitsync.SyncState
import com.zangetsu101.pass.gitsync.SyncStatus
import com.zangetsu101.pass.keymanagement.SshKeyPair
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.eclipse.jgit.lib.PersonIdent
import org.eclipse.jgit.lib.ProgressMonitor
import java.io.File
import java.nio.file.Path
import java.time.Instant

/**
 * A git working copy in [root] with no JGit and no remote.
 * Git tracks a file only after [seed] or a commit. A commit changes the file on disk and goes into [commits].
 * `GitSyncContract` checks the commits against `GitSyncImpl`.
 * The fake does not have the checks of `GitSyncImpl` for a busy repository and for paths that differ only in case.
 * [sync], [push], [syncStatus] and [discardUnpushed] have scripted answers.
 * [commitAnswer] runs before each commit. A commit fails when it throws.
 */
internal class FakeGitSync(
    private val root: File,
) : GitSync {
    class Commit(
        val path: String,
        val message: String,
        val info: FileCommitInfo,
    )

    private val tracked = mutableSetOf<String>()
    private val lastCommits = mutableMapOf<String, FileCommitInfo>()
    private var commitCount = 0
    private val recorded = mutableListOf<Commit>()

    /** The commits that the code under test made. They do not include the [seed] commits. */
    val commits: List<Commit> get() = recorded.toList()
    val messages: List<String> get() = recorded.map { it.message }

    var syncAnswer: suspend () -> SyncResult = { SyncResult(emptyList(), emptyList(), pushedCommits = 0, Instant.EPOCH) }
    var pushAnswer: suspend () -> Unit = {}
    var statusAnswer: suspend () -> SyncStatus = { SyncStatus() }
    var discardAnswer: suspend (expected: SyncStatus) -> Unit = {}
    var commitAnswer: suspend () -> Unit = {}

    override val syncState: StateFlow<SyncState> = MutableStateFlow(SyncState())

    /** Writes [ciphertext] at [path] as a commit that a pull brought in. */
    fun seed(
        path: String,
        ciphertext: ByteArray,
    ) {
        entryFile(path).apply { parentFile?.mkdirs() }.writeBytes(ciphertext)
        tracked += path
        lastCommits[path] = nextCommit()
    }

    override suspend fun sync(): SyncResult = syncAnswer()

    override suspend fun commitEdit(
        path: String,
        message: String,
        prepare: (root: File, originalCiphertext: ByteArray) -> EncryptedEdit,
    ): FileCommitInfo {
        commitAnswer()
        val file = checkedFile(path, insert = false)
        val edit = prepare(root.canonicalFile, file.readBytes())
        file.writeBytes(edit.ciphertext)
        return record(path, message)
    }

    override suspend fun commitInsert(
        path: String,
        message: String,
        prepare: (root: File, originalCiphertext: ByteArray?) -> EncryptedEdit,
    ): FileCommitInfo {
        commitAnswer()
        val file = checkedFile(path, insert = true)
        val edit = prepare(root.canonicalFile, if (path in tracked) file.readBytes() else null)
        file.parentFile?.mkdirs()
        file.writeBytes(edit.ciphertext)
        tracked += path
        return record(path, message)
    }

    override suspend fun commitDelete(
        path: String,
        message: String,
        prepare: (originalCiphertext: ByteArray) -> PersonIdent,
    ): FileCommitInfo {
        commitAnswer()
        val file = checkedFile(path, insert = false)
        prepare(file.readBytes())
        file.delete()
        generateSequence(file.parentFile) { it.parentFile }
            .takeWhile { it != root.canonicalFile && it.list().isNullOrEmpty() }
            .forEach { it.delete() }
        tracked -= path
        return record(path, message)
    }

    override suspend fun push() = pushAnswer()

    override suspend fun syncStatus() = statusAnswer()

    override suspend fun lastCommitForFile(repoRelativePath: String): FileCommitInfo? = lastCommits[repoRelativePath]

    override suspend fun clone(
        remoteUrl: String,
        localPath: Path,
        sshKeyPair: SshKeyPair?,
        progressMonitor: ProgressMonitor?,
    ) = throw UnsupportedOperationException("the fake has no remote")

    override suspend fun discardUnpushed(expected: SyncStatus) = discardAnswer(expected)

    private fun entryFile(path: String): File {
        val canonicalRoot = root.canonicalFile
        val file = File(canonicalRoot, path)
        if (!path.endsWith(".gpg") || file != file.canonicalFile || !file.toPath().startsWith(canonicalRoot.toPath())) {
            throw SyncError.EditRejected("invalid entry path")
        }
        return file
    }

    /** Applies the checks of `GitSyncImpl` on a tracked or untracked path. */
    private fun checkedFile(
        path: String,
        insert: Boolean,
    ): File {
        val file = entryFile(path)
        val isTracked = path in tracked
        if ((!insert || isTracked) && !file.isFile) throw SyncError.EditRejected("entry no longer exists")
        if (!isTracked && (!insert || file.exists())) throw SyncError.EditRejected("path is already in use or is not tracked")
        return file
    }

    private fun record(
        path: String,
        message: String,
    ): FileCommitInfo {
        val info = nextCommit()
        lastCommits[path] = info
        recorded += Commit(path, message, info)
        return info
    }

    private fun nextCommit(): FileCommitInfo {
        commitCount++
        return FileCommitInfo("%07x".format(commitCount), Instant.ofEpochSecond(commitCount.toLong()))
    }
}
