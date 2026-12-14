// SPDX-License-Identifier: GPL-3.0-or-later
package com.zangetsu101.pass.gitsync

import android.content.Context
import android.util.Log
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.zangetsu101.pass.keymanagement.SshKeyPair
import com.zangetsu101.pass.keymanagement.ssh.SshKeyStore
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
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.security.Security
import java.time.Clock
import java.time.Instant
import javax.inject.Inject
import javax.inject.Singleton

private val GITHUB_HOST_FINGERPRINTS =
    setOf(
        "SHA256:+DiY3wvvV6TuJJhbpZisF/zLDA0zPMSvHdkr4UvCOqU", // ed25519
        "SHA256:p2QAMXNIC1TJYWeIOttrVc98/R1BUFWu3/LiyKgUfQM", // ecdsa-nistp256
        "SHA256:uNiVztksCsDhcc0u9e8BujQXVUpKZIDTMczCvj3tD2s", // rsa
    )

internal val Context.gitSyncDataStore by preferencesDataStore("git_sync")
private const val PUSH_REJECTED_MESSAGE = "the remote rejected the push. check that your ssh key has write access and try again."
private val KEY_LAST_SYNC = longPreferencesKey("last_sync_epoch_ms")
private val KEY_REMOTE_URL = stringPreferencesKey("remote_url")
private val KEY_REPO_PATH = stringPreferencesKey("repo_path")

internal suspend fun Context.repositoryDirectory(): File {
    val path = gitSyncDataStore.data.first()[KEY_REPO_PATH]
    return if (path != null) File(path) else File(filesDir, "repo")
}

@Singleton
class GitSyncImpl
    @Inject
    constructor(
        @ApplicationContext private val context: Context,
        private val sshKeyStore: SshKeyStore,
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
                    context.gitSyncDataStore.edit {
                        it[KEY_REMOTE_URL] = remoteUrl
                        it[KEY_REPO_PATH] = localPath.toAbsolutePath().toString()
                        it[KEY_LAST_SYNC] = now.toEpochMilli()
                    }
                    state.value = SyncState(status = SyncStatus(lastSyncTime = now))
                    openRepo(localPath.toFile()).use { publishStatus(it) }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    throw remoteError(e) ?: SyncError.CloneFailure(e)
                }
            }
        }

        override suspend fun sync(): SyncResult =
            withRepositoryLock {
                state.update { it.copy(command = "git fetch", error = null, completed = false) }
                try {
                    openRepo(context.repositoryDirectory()).use { git ->
                        try {
                            syncRepository(git)
                        } finally {
                            withContext(NonCancellable) { publishStatus(git) }
                        }
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: Exception) {
                    val error = syncStepError(failure, state.value.command ?: "sync")
                    state.update { it.copy(error = error, completed = false) }
                    throw error
                } finally {
                    state.update { it.copy(command = null) }
                }
            }

        private suspend fun syncRepository(git: Git): SyncResult {
            val repo = git.repository
            val before = requireNotNull(repo.resolve(Constants.HEAD))
            val remote = remoteBranch(git)
            val callback = remoteSshKey()?.let(::makeSshCallback)
            state.update { it.copy(command = "git fetch ${remote.name}") }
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
                    ?: throw SyncError.RecoveryFailure("the tracked branch is missing. check the remote branch.")
            if (before != upstream) {
                val base =
                    mergeBase(repo, before, upstream)
                        ?: throw SyncError.RecoveryFailure("the remote replaced its history. check the remote branch before syncing.")
                if (base != upstream) {
                    if (base != before) {
                        val localPaths = commitsBetween(git, upstream, before).flatMap { entryPaths(git, it) }.toSet()
                        val remotePaths = commitsBetween(git, before, upstream).flatMap { entryPaths(git, it) }.toSet()
                        val conflicts = localPaths.intersect(remotePaths).sorted()
                        if (conflicts.isNotEmpty()) throw SyncError.Conflict(conflicts)
                    }
                    state.update { it.copy(command = "git rebase ${remote.trackingRef.removePrefix(Constants.R_REMOTES)}") }
                    rebase(git, upstream)
                }
            }
            val after = repo.resolve(Constants.HEAD)
            if (after != upstream) {
                state.update { it.copy(command = "git push ${remote.name}") }
                pushBranch(git, remote, callback)
            }
            val lastSync = recordSyncTime()
            val diff = diffEntries(git, before, after)
            state.update { it.copy(completed = true) }
            return SyncResult(
                newEntries = diff.map { it.newPath }.filter { it.endsWith(".gpg") },
                removedEntries =
                    diff
                        .filter { it.changeType == DiffEntry.ChangeType.DELETE }
                        .map { it.oldPath }
                        .filter { it.endsWith(".gpg") },
                lastSyncTime = lastSync,
            )
        }

        override suspend fun syncStatus(): SyncStatus =
            withRepositoryLock {
                val root = context.repositoryDirectory()
                val status = if (File(root, ".git").exists()) openRepo(root).use { readStatus(it) } else SyncStatus()
                state.update { it.copy(status = status) }
                status
            }

        override suspend fun discardUnpushed(expected: SyncStatus) {
            withRepositoryLock {
                openRepo(context.repositoryDirectory()).use { git ->
                    val current = readStatus(git)
                    if (
                        state.value.error !is SyncError.Conflict || current != expected || current.upstreamCommit == null ||
                        current.unpushed.isEmpty() || git.repository.repositoryState != RepositoryState.SAFE ||
                        !git.status().call().isClean
                    ) {
                        throw SyncError.RecoveryFailure("the working copy changed. return home and sync again before discarding.")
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

        /** Keeps a Conflict, so that the user can still discard the unpushed commits. */
        private fun SyncError?.keptConflict(): SyncError.Conflict? = this as? SyncError.Conflict

        private fun rebase(
            git: Git,
            upstream: ObjectId,
        ) {
            if (git.repository.repositoryState != RepositoryState.SAFE || !git.status().call().isClean) {
                throw SyncError.RecoveryFailure("the working copy has unfinished changes. resolve them before syncing.")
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
                    throw SyncError.RecoveryFailure("could not rebase the local changes (${result.status.name.lowercase()}).")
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

        /** Only a push can be rejected for write access, so [clone] uses [remoteError] and not this function. */
        private fun syncStepError(
            failure: Exception,
            command: String,
        ): SyncError {
            if (failure is SyncError) return failure
            val message = failure.message.orEmpty()
            if (failure is TransportException &&
                (message.contains("write access", ignoreCase = true) || message.contains("read only", ignoreCase = true))
            ) {
                return SyncError.RecoveryFailure(PUSH_REJECTED_MESSAGE)
            }
            return remoteError(failure) ?: SyncError.RecoveryFailure("$command failed. try syncing again.")
        }

        /** Returns null when the failure did not come from the remote. */
        private fun remoteError(failure: Exception): SyncError? {
            // JGit wraps this cause in InvalidRemoteException for a clone or a fetch, and in TransportException for a push.
            if (generateSequence<Throwable>(failure) { it.cause }.any { it is NoRemoteRepositoryException }) {
                return SyncError.RemoteNotFound()
            }
            if (failure !is TransportException) return null
            val message = failure.message.orEmpty()
            return if (message.contains("auth", ignoreCase = true) || message.contains("publickey", ignoreCase = true)) {
                SyncError.AuthFailure()
            } else {
                SyncError.RemoteUnreachable()
            }
        }

        /** The time from [clock], in the millisecond precision of the stored sync time. */
        private fun now(): Instant = Instant.ofEpochMilli(clock.millis())

        private suspend fun recordSyncTime(): Instant {
            val now = now()
            try {
                context.gitSyncDataStore.edit { it[KEY_LAST_SYNC] = now.toEpochMilli() }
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
                    ?: context.gitSyncDataStore.data
                        .first()[KEY_LAST_SYNC]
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
                val root = context.repositoryDirectory().canonicalFile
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
                        state.update {
                            it.copy(error = it.error.keptConflict(), completed = false)
                        }
                        publishStatus(git)
                        FileCommitInfo(commit.name.take(7), Instant.ofEpochSecond(commit.commitTime.toLong()))
                    }
                }
            }

        override suspend fun push() {
            withRepositoryLock {
                openRepo(context.repositoryDirectory()).use { git ->
                    val remote = remoteBranch(git)
                    if (git.repository.resolve(remote.trackingRef) == git.repository.resolve(Constants.HEAD)) return@use

                    val command = "git push ${remote.name}"
                    state.update { it.copy(command = command) }
                    try {
                        pushBranch(git, remote, remoteSshKey()?.let(::makeSshCallback))
                        recordSyncTime()
                        state.update { it.copy(error = null) }
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (failure: Exception) {
                        val error = syncStepError(failure, command)
                        state.update { it.copy(error = it.error.keptConflict() ?: error) }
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
            val trackingRef = "refs/remotes/$name/${destination.removePrefix("refs/heads/")}"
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
            val updates = command.call().flatMap { it.remoteUpdates }
            if (updates.isEmpty() ||
                updates.any {
                    it.status != RemoteRefUpdate.Status.OK && it.status != RemoteRefUpdate.Status.UP_TO_DATE
                }
            ) {
                throw SyncError.RecoveryFailure(PUSH_REJECTED_MESSAGE)
            }
        }

        private suspend fun remoteSshKey(): SshKeyPair? {
            val url = context.gitSyncDataStore.data.first()[KEY_REMOTE_URL]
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
                val dir = context.repositoryDirectory()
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
