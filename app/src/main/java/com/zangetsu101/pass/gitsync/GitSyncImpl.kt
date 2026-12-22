// SPDX-License-Identifier: GPL-3.0-or-later
package com.zangetsu101.pass.gitsync

import android.content.Context
import android.util.Log
import com.zangetsu101.pass.keymanagement.SshKeyPair
import com.zangetsu101.pass.keymanagement.ssh.SshKeyStore
import com.zangetsu101.pass.preferences.AppPreferences
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.apache.sshd.common.config.keys.KeyUtils
import org.apache.sshd.common.digest.BuiltinDigests
import org.bouncycastle.jce.provider.BouncyCastleProvider
import org.eclipse.jgit.api.Git
import org.eclipse.jgit.api.RebaseCommand
import org.eclipse.jgit.api.RebaseResult
import org.eclipse.jgit.api.ResetCommand.ResetType
import org.eclipse.jgit.api.TransportConfigCallback
import org.eclipse.jgit.api.errors.TransportException
import org.eclipse.jgit.diff.DiffEntry
import org.eclipse.jgit.dircache.DirCacheEditor
import org.eclipse.jgit.dircache.DirCacheEntry
import org.eclipse.jgit.errors.NoRemoteRepositoryException
import org.eclipse.jgit.lib.Constants
import org.eclipse.jgit.lib.ObjectId
import org.eclipse.jgit.lib.ObjectInserter
import org.eclipse.jgit.lib.PersonIdent
import org.eclipse.jgit.lib.ProgressMonitor
import org.eclipse.jgit.lib.Repository
import org.eclipse.jgit.lib.RepositoryState
import org.eclipse.jgit.revwalk.RevCommit
import org.eclipse.jgit.revwalk.RevWalk
import org.eclipse.jgit.revwalk.filter.RevFilter
import org.eclipse.jgit.transport.RefSpec
import org.eclipse.jgit.transport.RemoteRefUpdate
import org.eclipse.jgit.transport.SshTransport
import org.eclipse.jgit.transport.sshd.ServerKeyDatabase
import org.eclipse.jgit.transport.sshd.SshdSessionFactory
import org.eclipse.jgit.treewalk.CanonicalTreeParser
import org.eclipse.jgit.treewalk.TreeWalk
import java.io.File
import java.io.IOException
import java.io.InterruptedIOException
import java.net.SocketException
import java.net.UnknownHostException
import java.nio.channels.UnresolvedAddressException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.security.Security
import java.time.Clock
import java.time.Instant
import java.util.concurrent.TimeoutException
import javax.inject.Inject
import javax.inject.Singleton

private val GITHUB_HOST_FINGERPRINTS =
    setOf(
        "SHA256:+DiY3wvvV6TuJJhbpZisF/zLDA0zPMSvHdkr4UvCOqU", // ed25519
        "SHA256:p2QAMXNIC1TJYWeIOttrVc98/R1BUFWu3/LiyKgUfQM", // ecdsa-nistp256
        "SHA256:uNiVztksCsDhcc0u9e8BujQXVUpKZIDTMczCvj3tD2s", // rsa
    )

private val PUSH_REJECTED_HINTS = listOf("write access", "read only", "push not permitted")

@Singleton
class GitSyncImpl
    @Inject
    constructor(
        @ApplicationContext private val context: Context,
        private val sshKeyStore: SshKeyStore,
        private val repository: RepositoryLocation,
        private val appPreferences: AppPreferences,
        private val clock: Clock,
    ) : GitSync {
        private val operations = Mutex()
        private val state = MutableStateFlow(SyncState())
        override val syncState = state.asStateFlow()

        init {
            // MINA SSHD's PathUtils rejects Android's empty "user.home". Set a valid path.
            System.setProperty("user.home", context.filesDir.absolutePath)
            // Android ships a stripped "BC" provider missing X25519/ECDH. Replace it with the
            // full Bouncy Castle so MINA SSHD's key-exchange factories resolve their JCE algorithms.
            Security.removeProvider("BC")
            Security.insertProviderAt(BouncyCastleProvider(), 1)
        }

        override suspend fun clone(
            remoteUrl: String,
            localPath: Path,
            sshKeyPair: SshKeyPair?,
            progressMonitor: ProgressMonitor?,
        ) {
            withRepositoryLock {
                try {
                    val cmd =
                        Git
                            .cloneRepository()
                            .setURI(remoteUrl)
                            .setDirectory(localPath.toFile())
                    if (sshKeyPair != null) {
                        cmd.setTransportConfigCallback(makeSshCallback(sshKeyPair))
                    }
                    if (progressMonitor != null) {
                        cmd.setProgressMonitor(progressMonitor)
                    }
                    cmd.call().close()
                    val now = now()
                    appPreferences.setLastSyncEpochMs(now.toEpochMilli())
                    state.value = SyncState(status = SyncStatus(lastSyncTime = now))
                    openRepo(localPath.toFile()).use { publishStatus(it) }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    throw knownRemoteErrorOrNull(e) ?: SyncError.CloneFailure(e)
                }
            }
        }

        override suspend fun sync(): SyncResult =
            withRepositoryLock {
                state.update { it.copy(command = GitCommand(GitOperation.FETCH), error = null, result = null) }
                try {
                    openRepo(repository.directory()).use { git ->
                        try {
                            syncRepository(git)
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (failure: Exception) {
                            throw conflictWithLastFetch(git) ?: failure
                        } finally {
                            withContext(NonCancellable) { publishStatus(git) }
                        }
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: Exception) {
                    val error = syncStepError(failure, state.value.command ?: GitCommand(GitOperation.FETCH))
                    state.update { it.copy(error = error) }
                    throw error
                } finally {
                    state.update { it.copy(command = null) }
                }
            }

        private suspend fun syncRepository(git: Git): SyncResult {
            val repo = git.repository
            val before = requireNotNull(repo.resolve(Constants.HEAD))
            val remote = remoteBranch(git)
            state.update { it.copy(command = GitCommand(GitOperation.FETCH, remote.name)) }
            val callback = remoteSshKey(git, remote)?.let(::makeSshCallback)
            val fetch =
                git
                    .fetch()
                    .setRemote(remote.name)
                    .setTimeout(30)
                    .setRemoveDeletedRefs(true)
            callback?.let(fetch::setTransportConfigCallback)
            fetch.call()

            val upstream =
                repo.resolve(remote.trackingRef)
                    ?: throw SyncError.BranchMissing(remote.trackingName)
            if (before != upstream) {
                val base =
                    mergeBase(repo, before, upstream)
                        ?: throw SyncError.UnrelatedHistories(remote.trackingName)
                if (base != upstream) {
                    conflictBetween(git, before, upstream)?.let { throw it }
                    state.update { it.copy(command = GitCommand(GitOperation.REBASE, remote.trackingName)) }
                    rebase(git, upstream)
                }
            }
            val after = repo.resolve(Constants.HEAD)
            val pushedCommits = commitsBetween(git, upstream, after).size
            if (pushedCommits > 0) {
                state.update { it.copy(command = remote.pushCommand) }
                pushBranch(git, remote, callback)
            }
            val lastSync = recordSyncTime()
            val diff = diffEntries(git, before, after)
            val result =
                SyncResult(
                    newEntries = diff.map { it.newPath }.filter { it.endsWith(".gpg") },
                    removedEntries =
                        diff
                            .filter { it.changeType == DiffEntry.ChangeType.DELETE }
                            .map { it.oldPath }
                            .filter { it.endsWith(".gpg") },
                    pushedCommits = pushedCommits,
                    lastSyncTime = lastSync,
                )
            state.update { it.copy(result = result) }
            return result
        }

        override suspend fun syncStatus(): SyncStatus =
            withRepositoryLock {
                val root = repository.directory()
                val (status, conflict) =
                    if (File(root, ".git").exists()) {
                        openRepo(root).use { readStatus(it) to conflictWithLastFetch(it) }
                    } else {
                        SyncStatus() to null
                    }
                state.update { it.copy(status = status, error = it.error ?: conflict) }
                status
            }

        private fun conflictWithLastFetch(git: Git): SyncError.Conflict? {
            val head = git.repository.resolve(Constants.HEAD) ?: return null
            val upstream = git.repository.resolve(remoteBranch(git).trackingRef) ?: return null
            return if (mergeBase(git.repository, head, upstream) == null) null else conflictBetween(git, head, upstream)
        }

        private fun conflictBetween(
            git: Git,
            head: ObjectId,
            upstream: ObjectId,
        ): SyncError.Conflict? {
            val localPaths = commitsBetween(git, upstream, head).flatMap { entryPaths(git, it) }
            if (localPaths.isEmpty()) return null
            val remotePaths = commitsBetween(git, head, upstream).flatMap { entryPaths(git, it) }
            val paths = localPaths.intersect(remotePaths.toSet()).sorted()
            return if (paths.isEmpty()) null else SyncError.Conflict(paths)
        }

        override suspend fun discardUnpushed(expected: SyncStatus) {
            withRepositoryLock {
                openRepo(repository.directory()).use { git ->
                    val current = readStatus(git)
                    if (
                        state.value.error !is SyncError.Conflict || current != expected || current.upstreamCommit == null ||
                        current.unpushed.isEmpty() || git.repository.repositoryState != RepositoryState.SAFE ||
                        !git.status().call().isClean
                    ) {
                        throw SyncError.DiscardRejected()
                    }
                    withContext(NonCancellable) {
                        git
                            .reset()
                            .setMode(ResetType.HARD)
                            .setRef(current.upstreamCommit)
                            .call()
                        state.value =
                            SyncState(
                                status = SyncStatus(current.lastSyncTime, current.upstreamCommit, current.upstreamCommit),
                            )
                    }
                }
            }
        }

        private fun rebase(
            git: Git,
            upstream: ObjectId,
        ) {
            if (git.repository.repositoryState != RepositoryState.SAFE || !git.status().call().isClean) {
                throw SyncError.WorkingCopyDirty()
            }
            try {
                val result = git.rebase().setUpstream(upstream).call()
                if (!result.status.isSuccessful) {
                    val conflicts =
                        git
                            .status()
                            .call()
                            .conflicting
                            .map { it.removeSuffix(".gpg") }
                            .sorted()
                    if (conflicts.isNotEmpty()) throw SyncError.Conflict(conflicts)
                    error("The rebase stopped with ${result.status}")
                }
            } finally {
                if (git.repository.repositoryState.isRebasing) {
                    check(
                        git
                            .rebase()
                            .setOperation(RebaseCommand.Operation.ABORT)
                            .call()
                            .status == RebaseResult.Status.ABORTED,
                    ) {
                        "Could not restore the working copy after rebase"
                    }
                }
            }
        }

        private fun syncStepError(
            failure: Exception,
            command: GitCommand,
        ): SyncError {
            if (failure is SyncError) return failure
            knownRemoteErrorOrNull(failure)?.let { return it }
            Log.w("GitSync", "$command failed", failure)
            return SyncError.CommandFailed(command)
        }

        private fun knownRemoteErrorOrNull(failure: Exception): SyncError? {
            val causes = generateSequence<Throwable>(failure) { it.cause }
            // JGit wraps this cause in InvalidRemoteException for a clone or a fetch, and in TransportException for a push.
            if (causes.any { it is NoRemoteRepositoryException }) return SyncError.RemoteNotFound()
            if (failure !is TransportException) return null
            if (causes.any(::isNetworkFailure)) return SyncError.RemoteUnreachable()
            val message = failure.message.orEmpty()
            val authFailed = message.contains("auth", ignoreCase = true) || message.contains("publickey", ignoreCase = true)
            return if (authFailed) SyncError.AuthFailure() else null
        }

        /** MINA SSHD throws [UnresolvedAddressException] when a host name has no address, as on a device with no network. */
        private fun isNetworkFailure(cause: Throwable): Boolean =
            cause is UnresolvedAddressException || cause is UnknownHostException || cause is SocketException ||
                cause is InterruptedIOException || cause is TimeoutException

        /** The time from [clock], in the millisecond precision of the stored sync time. */
        private fun now(): Instant = Instant.ofEpochMilli(clock.millis())

        private suspend fun recordSyncTime(): Instant {
            val now = now()
            try {
                appPreferences.setLastSyncEpochMs(now.toEpochMilli())
            } catch (failure: IOException) {
                Log.w("GitSync", "Could not save the sync time", failure)
            }
            state.update { it.copy(status = it.status.copy(lastSyncTime = now)) }
            return now
        }

        private suspend fun publishStatus(git: Git) {
            try {
                val status = readStatus(git)
                state.update { it.copy(status = status) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                Log.w("GitSync", "Could not refresh the repository status", failure)
            }
        }

        private suspend fun readStatus(git: Git): SyncStatus {
            val repo = git.repository
            val head = repo.resolve(Constants.HEAD)
            val upstream = repo.resolve(remoteBranch(git).trackingRef)
            val lastSync =
                state.value.status.lastSyncTime
                    ?: appPreferences.lastSyncEpochMs
                        .first()
                        ?.let(Instant::ofEpochMilli)
            if (head == null || upstream == null) return SyncStatus(lastSync, head?.name)
            val unpushed =
                commitsBetween(git, upstream, head).map { commit ->
                    UnpushedCommit(commit.fullMessage.trimEnd(), entryPaths(git, commit))
                }
            val base = if (unpushed.isEmpty()) null else mergeBase(repo, head, upstream)
            val paths =
                base?.let { diffEntries(git, it, head) }.orEmpty().mapNotNull { change ->
                    val deleted = change.changeType == DiffEntry.ChangeType.DELETE
                    val path = if (deleted) change.oldPath else change.newPath
                    if (!path.endsWith(".gpg")) return@mapNotNull null
                    val action =
                        when (change.changeType) {
                            DiffEntry.ChangeType.ADD -> EntryChangeAction.ADDED
                            DiffEntry.ChangeType.DELETE -> EntryChangeAction.DELETED
                            else -> EntryChangeAction.EDITED
                        }
                    EntryChange(path.removeSuffix(".gpg"), action)
                }
            return SyncStatus(lastSync, head.name, upstream.name, unpushed, paths)
        }

        private fun mergeBase(
            repo: Repository,
            head: ObjectId,
            upstream: ObjectId,
        ): ObjectId? =
            RevWalk(repo).use { walk ->
                walk.revFilter = RevFilter.MERGE_BASE
                walk.markStart(walk.parseCommit(head))
                walk.markStart(walk.parseCommit(upstream))
                walk.next()
            }

        private fun commitsBetween(
            git: Git,
            from: ObjectId,
            to: ObjectId,
        ) = if (from == to) {
            emptyList()
        } else {
            git
                .log()
                .addRange(from, to)
                .call()
                .toList()
        }

        private fun entryPaths(
            git: Git,
            commit: RevCommit,
        ): List<String> {
            val paths =
                if (commit.parentCount == 0) {
                    TreeWalk(git.repository).use { walk ->
                        walk.addTree(commit.tree)
                        walk.isRecursive = true
                        buildList { while (walk.next()) add(walk.pathString) }
                    }
                } else {
                    diffEntries(git, commit.getParent(0), commit).flatMap { listOf(it.oldPath, it.newPath) }
                }
            return paths
                .filter { it.endsWith(".gpg") }
                .distinct()
                .sorted()
                .map { it.removeSuffix(".gpg") }
        }

        override suspend fun commitEdit(
            path: String,
            message: String,
            prepare: (root: File, originalCiphertext: ByteArray) -> EncryptedEdit,
        ): FileCommitInfo =
            commitEntry(path, insert = false, message) { root, original ->
                EntryChange.Write(prepare(root, checkNotNull(original)))
            }

        override suspend fun commitInsert(
            path: String,
            message: String,
            prepare: (root: File, originalCiphertext: ByteArray?) -> EncryptedEdit,
        ): FileCommitInfo =
            commitEntry(path, insert = true, message) { root, original ->
                EntryChange.Write(prepare(root, original))
            }

        override suspend fun commitDelete(
            path: String,
            message: String,
            prepare: (originalCiphertext: ByteArray) -> PersonIdent,
        ): FileCommitInfo =
            commitEntry(path, insert = false, message) { _, original ->
                EntryChange.Delete(prepare(checkNotNull(original)))
            }

        private sealed interface EntryChange {
            val author: PersonIdent

            class Write(
                override val author: PersonIdent,
                val ciphertext: ByteArray,
            ) : EntryChange {
                constructor(edit: EncryptedEdit) : this(edit.author, edit.ciphertext)
            }

            class Delete(
                override val author: PersonIdent,
            ) : EntryChange
        }

        private suspend fun commitEntry(
            path: String,
            insert: Boolean,
            message: String,
            prepare: (root: File, originalCiphertext: ByteArray?) -> EntryChange,
        ): FileCommitInfo =
            withRepositoryLock {
                val root = repository.directory().canonicalFile
                val file = File(root, path)
                if (!path.endsWith(".gpg") || file != file.canonicalFile || !file.toPath().startsWith(root.toPath())) {
                    throw SyncError.EditRejected("invalid entry path")
                }
                if (insert) root.caseConflictMessage(path)?.let { throw SyncError.EditRejected(it) }
                openRepo(root).use { git ->
                    if (git.repository.repositoryState != RepositoryState.SAFE) {
                        throw SyncError.EditRejected("repository is busy")
                    }
                    val indexEntry = git.repository.readDirCache().getEntry(path)
                    if ((!insert || indexEntry != null) && !file.isFile) {
                        throw SyncError.EditRejected("entry no longer exists")
                    }
                    if (indexEntry == null && (!insert || file.exists())) {
                        throw SyncError.EditRejected("path is already in use or is not tracked")
                    }
                    if (insert) git.repository.committedCaseConflictMessage(path)?.let { throw SyncError.EditRejected(it) }
                    val before = git.repository.resolve(Constants.HEAD)
                    val original = indexEntry?.let { file.readBytes() }
                    val change = prepare(root, original)
                    val missingFolders = generateSequence(file.parentFile) { it.parentFile }.takeWhile { !it.exists() }.toList()
                    withContext(NonCancellable) {
                        val commit =
                            try {
                                when (change) {
                                    is EntryChange.Delete -> {
                                        git.rm().addFilepattern(path).call()
                                        check(!file.exists()) { "could not remove entry file" }
                                    }

                                    is EntryChange.Write -> {
                                        Files.createDirectories(file.parentFile!!.toPath())
                                        replaceFile(file, change.ciphertext)
                                        // JGit setOnly needs a new file in the index. It excludes other staged files.
                                        if (indexEntry == null) git.add().addFilepattern(path).call()
                                    }
                                }
                                git
                                    .commit()
                                    .setOnly(path)
                                    .setAuthor(change.author)
                                    .setCommitter(change.author)
                                    .setSign(false)
                                    .setMessage(message)
                                    .call()
                            } catch (failure: Exception) {
                                val after = git.repository.resolve(Constants.HEAD)
                                val expectedBlob =
                                    when (change) {
                                        is EntryChange.Delete -> {
                                            null
                                        }

                                        is EntryChange.Write -> {
                                            ObjectInserter.Formatter().use { it.idFor(Constants.OBJ_BLOB, change.ciphertext) }
                                        }
                                    }
                                if (after != null && after != before && git.repository.resolve("HEAD:$path") == expectedBlob) {
                                    // A post-commit error can occur after HEAD has already advanced.
                                    git.repository.parseCommit(after)
                                } else {
                                    try {
                                        if (original == null) {
                                            Files.deleteIfExists(file.toPath())
                                            removeIndexEntry(git.repository, path)
                                            missingFolders.forEach { Files.deleteIfExists(it.toPath()) }
                                        } else {
                                            if (change is EntryChange.Delete) Files.createDirectories(file.parentFile!!.toPath())
                                            replaceFile(file, original)
                                            restoreIndexEntry(git.repository, checkNotNull(indexEntry))
                                        }
                                    } catch (rollbackFailure: Exception) {
                                        failure.addSuppressed(rollbackFailure)
                                    }
                                    throw failure
                                }
                            }
                        state.update { it.copy(error = it.error as? SyncError.Conflict, result = null) }
                        publishStatus(git)
                        FileCommitInfo(commit.name.take(7), Instant.ofEpochSecond(commit.commitTime.toLong()))
                    }
                }
            }

        override suspend fun push() {
            withRepositoryLock {
                openRepo(repository.directory()).use { git ->
                    val remote = remoteBranch(git)
                    if (git.repository.resolve(remote.trackingRef) == git.repository.resolve(Constants.HEAD)) return@use

                    state.update { it.copy(command = remote.pushCommand) }
                    try {
                        pushBranch(git, remote, remoteSshKey(git, remote)?.let(::makeSshCallback))
                        recordSyncTime()
                        state.update { it.copy(error = null) }
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (failure: Exception) {
                        val error = syncStepError(failure, remote.pushCommand)
                        val conflict = conflictWithLastFetch(git)
                        state.update { it.copy(error = conflict ?: error) }
                        throw error
                    } finally {
                        withContext(NonCancellable) {
                            publishStatus(git)
                            state.update { it.copy(command = null) }
                        }
                    }
                }
            }
        }

        private data class RemoteBranch(
            val name: String,
            val destination: String,
        ) {
            val trackingName = "$name/${destination.removePrefix(Constants.R_HEADS)}"
            val pushCommand = GitCommand(GitOperation.PUSH, name)
            val trackingRef = "${Constants.R_REMOTES}$trackingName"
        }

        private fun remoteBranch(git: Git): RemoteBranch {
            val branch = git.repository.fullBranch
            check(branch.startsWith(Constants.R_HEADS)) { "Repository has no checked-out branch" }
            val branchName = branch.removePrefix(Constants.R_HEADS)
            val config = git.repository.config
            return RemoteBranch(
                config.getString("branch", branchName, "remote") ?: "origin",
                config.getString("branch", branchName, "merge") ?: branch,
            )
        }

        private fun pushBranch(
            git: Git,
            remote: RemoteBranch,
            callback: TransportConfigCallback?,
        ) {
            val command =
                git
                    .push()
                    .setRemote(remote.name)
                    .setRefSpecs(RefSpec("${git.repository.fullBranch}:${remote.destination}"))
                    .setTimeout(30)
            callback?.let(command::setTransportConfigCallback)
            val updates =
                try {
                    command.call().flatMap { it.remoteUpdates }
                } catch (failure: TransportException) {
                    // JGit reports "push not permitted" when the remote allows a fetch but refuses receive-pack,
                    // for example for a read-only deploy key on GitHub.
                    val rejected = PUSH_REJECTED_HINTS.any { failure.message.orEmpty().contains(it, ignoreCase = true) }
                    throw if (rejected) SyncError.PushRejected() else failure
                }
            val statuses = updates.map { it.status }
            val remoteAheadStatuses = setOf(RemoteRefUpdate.Status.REJECTED_NONFASTFORWARD, RemoteRefUpdate.Status.REJECTED_REMOTE_CHANGED)
            if (statuses.any(remoteAheadStatuses::contains)) {
                throw SyncError.RemoteAhead(remote.pushCommand)
            }
            val acceptedStatuses = setOf(RemoteRefUpdate.Status.OK, RemoteRefUpdate.Status.UP_TO_DATE)
            check(statuses.isNotEmpty() && acceptedStatuses.containsAll(statuses)) {
                "The remote did not take the push: ${updates.map { "${it.status} ${it.message.orEmpty()}" }}"
            }
        }

        private fun remoteSshKey(
            git: Git,
            remote: RemoteBranch,
        ): SshKeyPair? {
            val url = git.repository.config.getString("remote", remote.name, "url")
            val isSsh = url?.startsWith("git@") == true || url?.startsWith("ssh://") == true
            return if (isSsh && sshKeyStore.exists()) sshKeyStore.getSshKey() else null
        }

        private suspend fun <T> withRepositoryLock(block: suspend () -> T): T =
            withContext(Dispatchers.IO) { operations.withLock { block() } }

        private fun removeIndexEntry(
            repository: Repository,
            path: String,
        ) {
            val index = repository.lockDirCache()
            try {
                val editor = index.editor()
                editor.add(DirCacheEditor.DeletePath(path))
                check(editor.commit()) { "could not remove index entry" }
            } finally {
                index.unlock()
            }
        }

        private fun restoreIndexEntry(
            repository: Repository,
            original: DirCacheEntry,
        ) {
            val index = repository.lockDirCache()
            try {
                val position = index.findEntry(original.pathString)
                val insertionPoint = if (position >= 0) position else -position - 1
                val builder = index.builder()
                if (insertionPoint > 0) builder.keep(0, insertionPoint)
                builder.add(original)
                val next = if (position >= 0) position + 1 else insertionPoint
                if (next < index.entryCount) builder.keep(next, index.entryCount - next)
                check(builder.commit()) { "could not restore index entry" }
            } finally {
                index.unlock()
            }
        }

        private fun replaceFile(
            file: File,
            content: ByteArray,
        ) {
            val temporary = Files.createTempFile(file.parentFile!!.toPath(), ".pass-", ".tmp")
            try {
                Files.write(temporary, content)
                Files.move(temporary, file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            } finally {
                Files.deleteIfExists(temporary)
            }
        }

        private fun makeSshCallback(keyPair: SshKeyPair): TransportConfigCallback {
            val sshDir = File(context.cacheDir, "ssh")
            val factory =
                object : SshdSessionFactory(null, null) {
                    override fun getSshDirectory(): File = sshDir

                    override fun getDefaultKeys(sshDir: File): List<SshKeyPair> = listOf(keyPair)

                    override fun getDefaultPreferredAuthentications(): String = "publickey"

                    override fun getServerKeyDatabase(
                        homeDir: File,
                        sshDir: File,
                    ): ServerKeyDatabase =
                        object : ServerKeyDatabase {
                            override fun lookup(
                                connectAddress: String,
                                remoteAddress: java.net.InetSocketAddress,
                                config: ServerKeyDatabase.Configuration,
                            ): List<java.security.PublicKey> = emptyList()

                            override fun accept(
                                connectAddress: String,
                                remoteAddress: java.net.InetSocketAddress,
                                serverKey: java.security.PublicKey,
                                config: ServerKeyDatabase.Configuration,
                                provider: org.eclipse.jgit.transport.CredentialsProvider?,
                            ): Boolean {
                                val fp = KeyUtils.getFingerPrint(BuiltinDigests.sha256, serverKey)
                                return fp in GITHUB_HOST_FINGERPRINTS
                            }
                        }
                }
            return TransportConfigCallback { transport ->
                if (transport is SshTransport) {
                    transport.sshSessionFactory = factory
                }
            }
        }

        override suspend fun lastCommitForFile(repoRelativePath: String): FileCommitInfo? =
            withContext(Dispatchers.IO) {
                val dir = repository.directory()
                if (!dir.exists()) return@withContext null
                runCatching {
                    openRepo(dir).use { git ->
                        val commits =
                            git
                                .log()
                                .addPath(repoRelativePath)
                                .setMaxCount(1)
                                .call()
                        val commit =
                            commits.iterator().let { if (it.hasNext()) it.next() else null }
                                ?: return@withContext null
                        FileCommitInfo(
                            commitHash = commit.name.take(7),
                            commitTime = Instant.ofEpochSecond(commit.commitTime.toLong()),
                        )
                    }
                }.getOrNull()
            }

        private fun openRepo(dir: File): Git = Git.open(dir)

        private fun diffEntries(
            git: Git,
            before: ObjectId,
            after: ObjectId,
        ): List<DiffEntry> {
            if (before == after) return emptyList()
            val reader = git.repository.newObjectReader()
            return try {
                val oldTree =
                    CanonicalTreeParser().apply {
                        reset(reader, git.repository.parseCommit(before).tree)
                    }
                val newTree =
                    CanonicalTreeParser().apply {
                        reset(reader, git.repository.parseCommit(after).tree)
                    }
                git
                    .diff()
                    .setOldTree(oldTree)
                    .setNewTree(newTree)
                    .call()
            } finally {
                reader.close()
            }
        }
    }
