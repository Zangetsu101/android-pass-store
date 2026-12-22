// SPDX-License-Identifier: GPL-3.0-or-later
package com.zangetsu101.pass.gitsync

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.sun.net.httpserver.HttpServer
import com.zangetsu101.pass.decryption.ciphertextDigest
import com.zangetsu101.pass.keymanagement.crypto.PlainCryptoStore
import com.zangetsu101.pass.keymanagement.gpg.GpgKeyStoreImpl
import com.zangetsu101.pass.keymanagement.ssh.SshKeyStoreImpl
import com.zangetsu101.pass.passstore.EntryWriter
import com.zangetsu101.pass.passstore.PassStoreImpl
import com.zangetsu101.pass.testing.InMemoryCryptoStore
import com.zangetsu101.pass.testing.armoredKey
import com.zangetsu101.pass.update.FakeClock
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.apache.sshd.server.SshServer
import org.apache.sshd.server.keyprovider.SimpleGeneratorHostKeyProvider
import org.eclipse.jgit.api.Git
import org.eclipse.jgit.api.RebaseResult
import org.eclipse.jgit.api.errors.ConcurrentRefUpdateException
import org.eclipse.jgit.errors.TransportException
import org.eclipse.jgit.events.RefsChangedListener
import org.eclipse.jgit.lib.PersonIdent
import org.eclipse.jgit.lib.Repository
import org.eclipse.jgit.lib.RepositoryState
import org.eclipse.jgit.storage.file.FileRepositoryBuilder
import org.eclipse.jgit.transport.AdvertiseRefsHook
import org.eclipse.jgit.transport.Daemon
import org.eclipse.jgit.transport.PreReceiveHook
import org.eclipse.jgit.transport.ReceiveCommand
import org.eclipse.jgit.transport.ReceivePack
import org.eclipse.jgit.transport.ServiceMayNotContinueException
import org.eclipse.jgit.transport.Transport
import org.eclipse.jgit.transport.TransportProtocol
import org.eclipse.jgit.transport.URIish
import org.eclipse.jgit.transport.UploadPack
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import java.net.InetSocketAddress
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.security.KeyStoreException
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

@RunWith(RobolectricTestRunner::class)
class GitSyncImplTest {
    private lateinit var remote: LocalRemote
    private lateinit var context: Context
    private lateinit var gitSync: GitSyncImpl
    private lateinit var repoDir: File
    private val bareRepo get() = remote.directory
    private val clock = FakeClock(CLONE_TIME.toEpochMilli())
    private val sshKeys = SshKeyStoreImpl(InMemoryCryptoStore(), InMemoryCryptoStore()).apply { generateSshKey() }

    @Before
    fun setup() {
        context = ApplicationProvider.getApplicationContext()
        remote = LocalRemote(context)
        gitSync = remote.gitSync(clock, sshKeyStore = sshKeys)
        repoDir = File(context.filesDir, "repo")
        remote.publish(ALICE, "dummy encrypted content", "initial")
    }

    @After
    fun teardown() {
        try {
            repoDir.deleteRecursively()
            File(context.filesDir, "custom-repo").deleteRecursively()
        } finally {
            remote.close()
        }
    }

    @Test
    fun `a delete through the entry writer pushes only the removal with the imported identity`() =
        runTest {
            publishRemoteEdit("shared/bob.gpg")
            publishRemoteEdit("shared/.gpg-id", "alice@example.com\n")
            gitSync.clone(remote.uri, repoDir.toPath())
            File(repoDir, "unrelated.gpg").writeText("unrelated")
            Git.open(repoDir).use { it.add().addFilepattern("unrelated.gpg").call() }
            val keyStore = GpgKeyStoreImpl(InMemoryCryptoStore()).apply { storeImportedGpgKey(armoredKey()) }
            val store = PassStoreImpl(ContextRepositoryLocation(context), Dispatchers.IO)
            val entry = checkNotNull(store.readEntry("shared/bob.gpg"))

            coroutineScope {
                EntryWriter(ContextRepositoryLocation(context), gitSync, store, keyStore, this, Dispatchers.IO)
                    .delete(entry, entry.encryptedFile.readBytes().ciphertextDigest())
            }

            assertEquals(setOf("unrelated.gpg"), Git.open(repoDir).use { it.status().call().added })
            Git.open(remote.directory).use { git ->
                val head =
                    git
                        .log()
                        .setMaxCount(1)
                        .call()
                        .single()
                assertEquals("Remove shared/bob from store.", head.fullMessage)
                assertEquals("Alice", head.authorIdent.name)
                assertEquals("alice@example.com", head.authorIdent.emailAddress)
                assertEquals(head.authorIdent, head.committerIdent)
                assertEquals(null, head.rawGpgSignature)
                assertEquals(null, git.repository.resolve("HEAD:shared/bob.gpg"))
                assertEquals(null, git.repository.resolve("HEAD:unrelated.gpg"))
                assertEquals("alice@example.com\n", blob(git, "shared/.gpg-id"))
            }
        }

    @Test
    fun `a delete that cannot update the branch restores the entry and keeps HEAD`() =
        runTest {
            gitSync.clone(remote.uri, repoDir.toPath())
            val originalHead = head(repoDir)
            lockBranchRef()

            val failure =
                runCatching {
                    gitSync.commitDelete(ALICE, "Remove web/github.com/alice from store.") { PersonIdent("Alice", "alice@example.com") }
                }.exceptionOrNull()

            assertRefLockFailure(failure)
            assertEquals(originalHead, head(repoDir))
            assertEquals("dummy encrypted content", File(repoDir, ALICE).readText())
            Git.open(repoDir).use { assertTrue(it.status().call().isClean) }
        }

    @Test
    fun `an injected repository location is the root for edits and for the index`() =
        runTest {
            val customDir = File(context.filesDir, "custom-repo")
            val customLocation = RepositoryLocation { customDir }
            val customSync = remote.gitSync(clock, repository = customLocation)
            customSync.clone(remote.uri, customDir.toPath())
            var editRoot: File? = null

            customSync.commitEdit(ALICE, ALICE_EDIT_MESSAGE) { root, _ ->
                editRoot = root
                EncryptedEdit("new ciphertext".toByteArray(), PersonIdent("Alice", "alice@example.com"))
            }

            assertEquals(customDir, editRoot)
            val indexedEntry = PassStoreImpl(customLocation, Dispatchers.IO).buildIndex().single { it.path == ALICE }
            assertEquals(File(customDir, ALICE), indexedEntry.encryptedFile)
        }

    @Test
    fun `commit and push update only the edited entry with the imported identity`() =
        runTest {
            gitSync.clone(remote.uri, repoDir.toPath())
            File(repoDir, "unrelated.gpg").writeText("unrelated")
            Git.open(repoDir).use { it.add().addFilepattern("unrelated.gpg").call() }

            val commit = edit("new ciphertext")
            assertEquals(EDIT_UNPUSHED, gitSync.syncState.value.status.unpushed)
            clock.nowMs = SYNC_TIME.toEpochMilli()
            gitSync.pushOrSync()

            assertEquals(emptyList<UnpushedCommit>(), gitSync.syncState.value.status.unpushed)
            assertEquals(SyncResult(emptyList(), emptyList(), pushedCommits = 1, SYNC_TIME), gitSync.syncState.value.outcome)
            assertEquals(SYNC_TIME, gitSync.syncStatus().lastSyncTime)
            assertEquals(SYNC_TIME, remote.gitSync(clock).syncStatus().lastSyncTime)
            Git.open(remote.directory).use { git ->
                val head =
                    git
                        .log()
                        .setMaxCount(1)
                        .call()
                        .single()
                assertEquals(commit.commitHash, head.name.take(7))
                assertEquals(ALICE_EDIT_MESSAGE, head.fullMessage)
                assertEquals("Alice", head.authorIdent.name)
                assertEquals("alice@example.com", head.authorIdent.emailAddress)
                assertEquals(null, head.rawGpgSignature)
                assertEquals("new ciphertext", blob(git, ALICE))
                assertEquals(null, git.repository.resolve("HEAD:unrelated.gpg"))
            }
            assertEquals(setOf("unrelated.gpg"), Git.open(repoDir).use { it.status().call().added })
        }

    @Test
    fun `an insert at a new path commits with the given message and leaves the working copy clean`() =
        runTest {
            gitSync.clone(remote.uri, repoDir.toPath())

            gitSync.commitInsert("new/example.com/alice.gpg", "Add given password.") { _, _ ->
                EncryptedEdit("ciphertext".toByteArray(), PersonIdent("Alice", "alice@example.com"))
            }

            Git.open(repoDir).use { git ->
                assertEquals(
                    "Add given password.",
                    git
                        .log()
                        .setMaxCount(1)
                        .call()
                        .single()
                        .fullMessage,
                )
                assertTrue(git.status().call().isClean)
            }
        }

    @Test
    fun `an insert over an existing entry commits with the given message and leaves the working copy clean`() =
        runTest {
            gitSync.clone(remote.uri, repoDir.toPath())

            gitSync.commitInsert(ALICE, "Add given password.") { _, _ ->
                EncryptedEdit("replacement".toByteArray(), PersonIdent("Alice", "alice@example.com"))
            }

            Git.open(repoDir).use { git ->
                assertEquals(
                    "Add given password.",
                    git
                        .log()
                        .setMaxCount(1)
                        .call()
                        .single()
                        .fullMessage,
                )
                assertTrue(git.status().call().isClean)
            }
        }

    @Test
    fun `commitInsert rejects a file name that differs only in case from an entry`() =
        runTest {
            gitSync.clone(remote.uri, repoDir.toPath())
            val originalHead = head(repoDir)

            val failure = runCatching { insert("web/github.com/Alice.gpg") }.exceptionOrNull()

            assertEquals(SyncError.EditRejected("\"Alice.gpg\" conflicts with \"alice.gpg\" on windows"), failure)
            assertEquals(originalHead, head(repoDir))
            Git.open(repoDir).use { assertTrue(it.status().call().isClean) }
        }

    @Test
    fun `commitInsert rejects a folder name that differs only in case from a folder`() =
        runTest {
            gitSync.clone(remote.uri, repoDir.toPath())
            val originalHead = head(repoDir)

            val failure = runCatching { insert("web/GitHub.com/bob.gpg") }.exceptionOrNull()

            assertEquals(SyncError.EditRejected("\"GitHub.com\" conflicts with \"github.com\" on windows"), failure)
            assertEquals(originalHead, head(repoDir))
            Git.open(repoDir).use { assertTrue(it.status().call().isClean) }
        }

    @Test
    fun `commitInsert rejects a file name that differs only in case from a tracked entry that is missing from disk`() =
        runTest {
            gitSync.clone(remote.uri, repoDir.toPath())
            val newPath = "web/github.com/Alice.gpg"
            assertTrue(File(repoDir, ALICE).delete())
            val originalHead = head(repoDir)
            Git.open(repoDir).use {
                it
                    .rm()
                    .setCached(true)
                    .addFilepattern(ALICE)
                    .call()
            }

            val failure = runCatching { insert(newPath) }.exceptionOrNull()

            assertEquals(SyncError.EditRejected("\"Alice.gpg\" conflicts with \"alice.gpg\" on windows"), failure)
            assertEquals(originalHead, head(repoDir))
            assertEquals(setOf(ALICE), Git.open(repoDir).use { it.status().call().removed })
            assertFalse(File(repoDir, newPath).exists())
        }

    @Test
    fun `an insert that cannot update the branch removes the new file and folders`() =
        runTest {
            gitSync.clone(remote.uri, repoDir.toPath())
            lockBranchRef()

            val failure = runCatching { insert("new/example.com/alice.gpg") }.exceptionOrNull()

            assertRefLockFailure(failure)
            assertFalse(File(repoDir, "new").exists())
            Git.open(repoDir).use { assertTrue(it.status().call().isClean) }
        }

    @Test
    fun `an edit that cannot update the branch restores the entry and keeps HEAD`() =
        runTest {
            gitSync.clone(remote.uri, repoDir.toPath())
            val originalHead = head(repoDir)
            lockBranchRef()

            val failure = runCatching { edit("new ciphertext") }.exceptionOrNull()

            assertRefLockFailure(failure)
            assertEquals(originalHead, head(repoDir))
            assertEquals("dummy encrypted content", File(repoDir, ALICE).readText())
            Git.open(repoDir).use { assertTrue(it.status().call().isClean) }
        }

    @Test
    fun `commitInsert rejects a commit while a rebase is in progress`() =
        runTest {
            gitSync.clone(remote.uri, repoDir.toPath())
            edit("local edit")
            publishRemoteEdit(ALICE)
            Git.open(repoDir).use { git ->
                git.fetch().call()
                val rebase = git.rebase().setUpstream("refs/remotes/origin/${git.repository.branch}").call()
                assertEquals(RebaseResult.Status.STOPPED, rebase.status)
                assertEquals(RepositoryState.REBASING_MERGE, git.repository.repositoryState)
            }
            val originalHead = head(repoDir)

            val failure = runCatching { insert("web/example.com/bob.gpg") }.exceptionOrNull()

            assertEquals(SyncError.EditRejected("repository is busy"), failure)
            assertEquals(originalHead, head(repoDir))
            assertFalse(File(repoDir, "web/example.com").exists())
        }

    @Test
    fun `a push to a missing repository reports a missing remote repository and keeps the edit as an unpushed commit`() =
        runTest {
            gitSync.clone(remote.uri, repoDir.toPath())
            val originalRemoteHead = head(remote.directory)
            val commit = edit("new ciphertext")
            setPushUrl(File(context.filesDir, "missing").toURI().toString())
            clock.nowMs = SYNC_TIME.toEpochMilli()

            val failure = runCatching { gitSync.pushOrSync() }.exceptionOrNull()

            assertEquals(SyncError.RemoteNotFound, failure)
            val state = gitSync.syncState.value
            assertEquals(EDIT_UNPUSHED, state.status.unpushed)
            assertEquals(SyncError.RemoteNotFound, state.error)
            assertEquals(CLONE_TIME, gitSync.syncStatus().lastSyncTime)
            assertEquals(commit.commitHash, head(repoDir).take(7))
            assertEquals(originalRemoteHead, head(remote.directory))
        }

    @Test
    fun `a push syncs one time when the remote is ahead and then pushes the edit`() =
        runTest {
            gitSync.clone(remote.uri, repoDir.toPath())
            edit("local edit")
            publishRemoteEdit("other.gpg")
            clock.nowMs = SYNC_TIME.toEpochMilli()

            gitSync.pushOrSync()

            assertEquals("remote edit", File(repoDir, "other.gpg").readText())
            assertEquals("local edit", Git.open(remote.directory).use { blob(it, ALICE) })
            assertEquals(head(repoDir), head(remote.directory))
            val state = gitSync.syncState.value
            assertEquals(SyncResult(listOf("other.gpg"), emptyList(), pushedCommits = 1, SYNC_TIME), state.outcome)
            assertEquals(null, state.error)
            assertFalse(state.syncing)
            assertTrue(state.status.isSynced)
        }

    @Test
    fun `a push reports the conflict and keeps the edit when the remote changed the same entry`() =
        runTest {
            gitSync.clone(remote.uri, repoDir.toPath())
            edit("local edit")
            publishRemoteEdit(ALICE)
            val remoteHead = head(remote.directory)

            val failure = runCatching { gitSync.pushOrSync() }.exceptionOrNull()

            assertEquals(ALICE_CONFLICT, failure)
            val state = gitSync.syncState.value
            assertEquals(ALICE_CONFLICT, state.error)
            assertFalse(state.syncing)
            assertEquals(EDIT_UNPUSHED, state.status.unpushed)
            assertEquals("local edit", File(repoDir, ALICE).readText())
            assertEquals(remoteHead, head(remote.directory))
        }

    @Test
    fun `a push that the remote does not permit reports a rejected push and keeps the edit as an unpushed commit`() =
        runTest {
            gitSync.clone(remote.uri, repoDir.toPath())
            edit("local edit")
            publishRemoteEdit("other.gpg")
            val remoteHead = head(remote.directory)
            clock.nowMs = SYNC_TIME.toEpochMilli()

            val failure = withReadOnlyPushUrl { runCatching { gitSync.pushOrSync() }.exceptionOrNull() }

            assertEquals(SyncError.PushRejected, failure)
            assertEquals(SyncError.PushRejected, gitSync.syncState.value.error)
            assertEquals(EDIT_UNPUSHED, gitSync.syncState.value.status.unpushed)
            assertEquals(CLONE_TIME, gitSync.syncStatus().lastSyncTime)
            assertEquals(remoteHead, head(remote.directory))
            assertFalse(File(repoDir, "other.gpg").exists())
        }

    @Test
    fun `a push that the remote refuses without write access reports a rejected push`() =
        runTest { assertPushRejected(refusal = "You need write access") }

    @Test
    fun `a push to a remote that is read only reports a rejected push`() =
        runTest { assertPushRejected(refusal = "this repository is read only") }

    @Test
    fun `a push to a remote that refuses the connection reports an unreachable remote`() =
        runTest {
            gitSync.clone(remote.uri, repoDir.toPath())
            edit("local edit")
            publishRemoteEdit("other.gpg")
            setPushUrl(File(context.filesDir, "missing").toURI().toString())
            assertEquals(SyncError.RemoteNotFound, runCatching { gitSync.pushOrSync() }.exceptionOrNull())
            setPushUrl("ssh://127.0.0.1:1/store.git")

            val failure = runCatching { gitSync.pushOrSync() }.exceptionOrNull()

            assertEquals(SyncError.RemoteUnreachable, failure)
            assertEquals(SyncError.RemoteUnreachable, gitSync.syncState.value.error)
            assertEquals(EDIT_UNPUSHED, gitSync.syncState.value.status.unpushed)
            assertFalse(File(repoDir, "other.gpg").exists())
        }

    @Test
    fun `a push to a url that git does not support reports the failed command`() =
        runTest {
            gitSync.clone(remote.uri, repoDir.toPath())
            edit("local edit")
            setPushUrl("unsupported://127.0.0.1/store.git")

            val failure = runCatching { gitSync.pushOrSync() }.exceptionOrNull()

            assertEquals(PUSH_FAILED, failure)
            assertEquals(PUSH_FAILED, gitSync.syncState.value.error)
        }

    @Test
    fun `a known conflict stays while a push syncs and goes away when the sync succeeds`() =
        runTest {
            gitSync.clone(remote.uri, repoDir.toPath())
            edit("local edit")
            publishRemoteEdit(ALICE)
            runCatching { gitSync.sync() }
            val errors = mutableListOf<SyncError?>()
            backgroundScope.launch(Dispatchers.Unconfined) { gitSync.syncState.collect { if (it.syncing) errors += it.error } }

            runCatching { gitSync.pushOrSync() }

            assertEquals(setOf(ALICE_CONFLICT), errors.toSet())

            Git.open(remote.directory).use { git ->
                val beforeRemoteEdit = git.repository.resolve("HEAD~1")
                git.repository
                    .updateRef("HEAD")
                    .apply { setNewObjectId(beforeRemoteEdit) }
                    .forceUpdate()
            }
            gitSync.sync()
            assertEquals(null, gitSync.syncState.value.error)
        }

    @Test
    fun `a push does not sync again when the remote is still ahead after one sync`() =
        runTest {
            gitSync.clone(remote.uri, repoDir.toPath())
            edit("local edit")
            val pushRemote = remote.fork()
            setPushUrl(pushRemote.uri)
            pushRemote.publish("other.gpg", "remote edit", "remote edit")

            val syncing = mutableListOf<Boolean>()
            backgroundScope.launch(Dispatchers.Unconfined) {
                gitSync.syncState
                    .map { it.syncing }
                    .distinctUntilChanged()
                    .collect { syncing += it }
            }

            val failure = runCatching { gitSync.pushOrSync() }.exceptionOrNull()

            assertEquals(SyncError.RemoteAhead(GitCommand(GitOperation.PUSH, "origin")), failure)
            assertEquals(SyncError.RemoteAhead(GitCommand(GitOperation.PUSH, "origin")), gitSync.syncState.value.error)
            assertEquals(listOf(false, true, false), syncing)
        }

    @Test
    fun `a new sync clears an earlier error that is not a conflict`() =
        runTest {
            gitSync.clone(remote.uri, repoDir.toPath())
            setRemoteUrl("origin", File(context.filesDir, "missing").toURI().toString())
            assertEquals(SyncError.RemoteNotFound, runCatching { gitSync.sync() }.exceptionOrNull())
            setRemoteUrl("origin", remote.uri)
            val errors = mutableListOf<SyncError?>()
            backgroundScope.launch(Dispatchers.Unconfined) { gitSync.syncState.collect { if (it.syncing) errors += it.error } }

            gitSync.sync()

            assertEquals(setOf(null), errors.toSet())
        }

    @Test
    fun `sync with no changes returns no new or removed entries`() =
        runTest {
            gitSync.clone(remote.uri, repoDir.toPath())
            clock.nowMs = SYNC_TIME.toEpochMilli()

            val result = gitSync.sync()

            assertEquals(SyncResult(emptyList(), emptyList(), pushedCommits = 0, SYNC_TIME), result)
        }

    @Test
    fun `sync fast-forwards and lists the new entry`() =
        runTest {
            gitSync.clone(remote.uri, repoDir.toPath())
            publishRemoteEdit("web/example.com/bob.gpg")
            clock.nowMs = SYNC_TIME.toEpochMilli()

            val result = gitSync.sync()

            assertEquals(SyncResult(listOf("web/example.com/bob.gpg"), emptyList(), pushedCommits = 0, SYNC_TIME), result)
            assertEquals("remote edit", File(repoDir, "web/example.com/bob.gpg").readText())
        }

    @Test
    fun `sync lists changed, renamed and deleted entries and skips other files`() =
        runTest {
            publishRemoteEdit("web/example.com/carol.gpg", "carol")
            publishRemoteEdit("web/example.com/dave.gpg", "dave")
            gitSync.clone(remote.uri, repoDir.toPath())
            remote.commit("remote changes") { work ->
                assertTrue(File(work, ALICE).delete())
                File(work, "web/example.org").mkdirs()
                assertTrue(File(work, "web/example.com/carol.gpg").renameTo(File(work, "web/example.org/carol.gpg")))
                File(work, "web/example.com/dave.gpg").writeText("changed dave")
                File(work, "web/example.com/erin.gpg").writeText("erin")
                File(work, "notes.txt").writeText("not an entry")
            }

            val result = gitSync.sync()

            assertEquals(listOf("web/example.com/dave.gpg", "web/example.com/erin.gpg", "web/example.org/carol.gpg"), result.newEntries)
            assertEquals(listOf("web/example.com/carol.gpg", ALICE), result.removedEntries)
        }

    @Test
    fun `sync pushes unpushed commits when the remote has no new commits`() =
        runTest {
            gitSync.clone(remote.uri, repoDir.toPath())
            val commit = edit("local edit")
            clock.nowMs = SYNC_TIME.toEpochMilli()

            val result = gitSync.sync()

            assertEquals(SyncResult(emptyList(), emptyList(), pushedCommits = 1, SYNC_TIME), result)
            assertEquals(commit.commitHash, head(remote.directory).take(7))
            val status = gitSync.syncState.value.status
            assertEquals(emptyList<UnpushedCommit>(), status.unpushed)
            assertEquals(head(remote.directory), status.localCommit)
            assertEquals(head(remote.directory), status.tracked?.commit)

            edit("another local edit")
            assertEquals(null, gitSync.syncState.value.outcome)
        }

    @Test
    fun `sync rebases split history and pushes both changes`() =
        runTest {
            gitSync.clone(remote.uri, repoDir.toPath())
            edit("first local edit")
            edit("local edit")
            publishRemoteEdit("remote_only.gpg", "remote")
            clock.nowMs = SYNC_TIME.toEpochMilli()

            val result = gitSync.sync()

            assertEquals(SyncResult(listOf("remote_only.gpg"), emptyList(), pushedCommits = 2, SYNC_TIME), result)
            assertEquals(result, gitSync.syncState.value.outcome)
            val status = gitSync.syncStatus()
            val remoteHead = head(remote.directory)
            assertEquals(remoteHead, status.localCommit)
            assertEquals(remoteHead, status.tracked?.commit)
            assertEquals(emptyList<UnpushedCommit>(), status.unpushed)
            Git.open(remote.directory).use { git ->
                assertEquals(
                    listOf(ALICE_EDIT_MESSAGE, ALICE_EDIT_MESSAGE, "remote edit", "initial"),
                    git.log().call().map { it.shortMessage },
                )
                assertEquals("local edit", blob(git, ALICE))
                assertEquals("remote", blob(git, "remote_only.gpg"))
            }
        }

    @Test
    fun `sync stops when the remote replaced its history`() =
        runTest {
            gitSync.clone(remote.uri, repoDir.toPath())
            val localHead = head(repoDir)
            remote.replaceHistory(ALICE, "new history")
            val remoteHead = head(remote.directory)

            val failure = runCatching { gitSync.sync() }.exceptionOrNull()

            val expected = SyncError.UnrelatedHistories("origin/master")
            assertEquals(expected, failure)
            assertEquals(expected, gitSync.syncState.value.error)
            val aliceAdded = UnpushedCommit(listOf(EntryChange("web/github.com/alice", EntryChangeAction.ADDED)))
            assertEquals(listOf(aliceAdded), gitSync.syncState.value.status.unpushed)
            assertEquals(localHead, head(repoDir))
            assertEquals(remoteHead, head(remote.directory))
        }

    @Test
    fun `sync reports a missing remote repository when the fetch finds no repository`() =
        runTest {
            gitSync.clone(remote.uri, repoDir.toPath())
            val localHead = head(repoDir)
            gitSync.sync()
            assertTrue(remote.directory.deleteRecursively())

            val failure = runCatching { gitSync.sync() }.exceptionOrNull()

            assertEquals(SyncError.RemoteNotFound, failure)
            assertEquals(SyncError.RemoteNotFound, gitSync.syncState.value.error)
            assertEquals(null, gitSync.syncState.value.outcome)
            assertEquals(localHead, head(repoDir))
        }

    @Test
    fun `sync reports a missing remote repository when the push finds no repository`() =
        runTest {
            gitSync.clone(remote.uri, repoDir.toPath())
            edit("local edit")
            setPushUrl(File(context.filesDir, "missing").toURI().toString())

            val failure = runCatching { gitSync.sync() }.exceptionOrNull()

            assertEquals(SyncError.RemoteNotFound, failure)
            assertEquals(SyncError.RemoteNotFound, gitSync.syncState.value.error)
            assertEquals(EDIT_UNPUSHED, gitSync.syncState.value.status.unpushed)
        }

    @Test
    fun `sync reports an unreachable remote when the remote refuses the connection`() =
        runTest {
            gitSync.clone(remote.uri, repoDir.toPath())
            val localHead = head(repoDir)
            setRemoteUrl("origin", "ssh://127.0.0.1:1/store.git")

            val failure = runCatching { gitSync.sync() }.exceptionOrNull()

            assertEquals(SyncError.RemoteUnreachable, failure)
            assertEquals(SyncError.RemoteUnreachable, gitSync.syncState.value.error)
            assertEquals(localHead, head(repoDir))
        }

    @Test
    fun `sync reports an unreachable remote when the host name has no address`() =
        runTest {
            gitSync.clone(remote.uri, repoDir.toPath())
            setRemoteUrl("origin", "ssh://no-such-host.invalid/store.git")

            val failure = runCatching { gitSync.sync() }.exceptionOrNull()

            assertEquals(SyncError.RemoteUnreachable, failure)
        }

    @Test
    fun `sync reports an unreachable remote when the host lookup or the connection times out`() =
        runTest {
            gitSync.clone(remote.uri, repoDir.toPath())
            setRemoteUrl("origin", "failing://remote/store.git")
            val causes = listOf(UnknownHostException(), SocketTimeoutException(), TimeoutException())

            val failures =
                causes.map { cause ->
                    val protocol = FailingProtocol(cause)
                    Transport.register(protocol)
                    try {
                        runCatching { gitSync.sync() }.exceptionOrNull()
                    } finally {
                        Transport.unregister(protocol)
                    }
                }

            val unreachable = SyncError.RemoteUnreachable
            assertEquals(listOf(unreachable, unreachable, unreachable), failures)
        }

    @Test
    fun `sync reports a failed fetch when the ssh host key is not a key of GitHub`() =
        runTest {
            gitSync.clone(remote.uri, repoDir.toPath())
            val failure =
                withSshServerThatIsNotGitHub { url ->
                    setRemoteUrl("origin", url)
                    runCatching { gitSync.sync() }.exceptionOrNull()
                }

            assertEquals(SyncError.CommandFailed(GitCommand(GitOperation.FETCH, "origin")), failure)
        }

    @Test
    fun `a clone from an ssh host that is not GitHub reports a clone failure`() =
        runTest {
            val failure =
                withSshServerThatIsNotGitHub { url ->
                    runCatching { gitSync.clone(url, repoDir.toPath(), sshKeys.getSshKey()) }.exceptionOrNull()
                }

            assertEquals(SyncError.CloneFailure::class, failure?.let { it::class })
        }

    @Test
    fun `sync reports an auth failure when the remote refuses the credentials`() =
        runTest {
            gitSync.clone(remote.uri, repoDir.toPath())

            val failure =
                withServerThatAsksForCredentials { url ->
                    setRemoteUrl("origin", url)
                    runCatching { gitSync.sync() }.exceptionOrNull()
                }

            assertEquals(SyncError.AuthFailure, failure)
        }

    @Test
    fun `sync reports a failed rebase and keeps the edit when git cannot update the branch`() =
        runTest {
            gitSync.clone(remote.uri, repoDir.toPath())
            edit("local edit")
            val localHead = head(repoDir)
            publishRemoteEdit("other.gpg")
            lockBranchRef()

            val failure = runCatching { gitSync.sync() }.exceptionOrNull()

            assertEquals(SyncError.CommandFailed(GitCommand(GitOperation.REBASE, "origin/master")), failure)
            assertEquals(localHead, head(repoDir))
            assertEquals("local edit", File(repoDir, ALICE).readText())
        }

    @Test
    fun `a push that creates the missing branch again reports all its commits`() =
        runTest {
            gitSync.clone(remote.uri, repoDir.toPath())
            Git.open(remote.directory).use { it.branchRename().setNewName("renamed").call() }
            runCatching { gitSync.sync() }
            edit("local edit")
            clock.nowMs = SYNC_TIME.toEpochMilli()

            gitSync.pushOrSync()

            assertEquals(SyncResult(emptyList(), emptyList(), pushedCommits = 2, SYNC_TIME), gitSync.syncState.value.outcome)
        }

    @Test
    fun `sync reports a missing branch when the remote no longer has the tracked branch`() =
        runTest {
            gitSync.clone(remote.uri, repoDir.toPath())
            Git.open(remote.directory).use { it.branchRename().setNewName("renamed").call() }

            val failure = runCatching { gitSync.sync() }.exceptionOrNull()

            assertEquals(SyncError.BranchMissing("origin/master"), failure)
        }

    @Test
    fun `the status lists each unpushed commit with its change, the newest first`() =
        runTest {
            gitSync.clone(remote.uri, repoDir.toPath())
            insert("dev/new.gpg")
            edit("local edit")
            gitSync.commitDelete(ALICE, "Remove web/github.com/alice from store.") { PersonIdent("Alice", "alice@example.com") }

            val status = gitSync.syncStatus()

            assertEquals(
                listOf(
                    UnpushedCommit(listOf(EntryChange("web/github.com/alice", EntryChangeAction.DELETED))),
                    ALICE_EDITED,
                    UnpushedCommit(listOf(EntryChange("dev/new", EntryChangeAction.ADDED))),
                ),
                status.unpushed,
            )
            assertEquals(TrackedBranch("master", "origin/master", head(remote.directory)), status.tracked)
        }

    @Test
    fun `sync does not rebase over a file that is not committed`() =
        runTest {
            gitSync.clone(remote.uri, repoDir.toPath())
            publishRemoteEdit("other.gpg")
            File(repoDir, ALICE).writeText("not committed")

            val failure = runCatching { gitSync.sync() }.exceptionOrNull()

            assertEquals(SyncError.WorkingCopyDirty, failure)
            assertEquals("not committed", File(repoDir, ALICE).readText())
        }

    @Test
    fun `sync reports a failed push when a rule of the remote declines the branch`() =
        runTest {
            gitSync.clone(remote.uri, repoDir.toPath())
            edit("local edit")

            val failure =
                withPushDaemon({
                    preReceiveHook =
                        PreReceiveHook { _, commands ->
                            commands.forEach { it.setResult(ReceiveCommand.Result.REJECTED_OTHER_REASON, "protected branch hook declined") }
                        }
                }) { runCatching { gitSync.sync() }.exceptionOrNull() }

            assertEquals(PUSH_FAILED, failure)
            assertEquals(EDIT_UNPUSHED, gitSync.syncState.value.status.unpushed)
        }

    @Test
    fun `sync reports a rejected push when the remote does not permit the push`() =
        runTest {
            gitSync.clone(remote.uri, repoDir.toPath())
            edit("local edit")
            val remoteHead = head(remote.directory)
            clock.nowMs = SYNC_TIME.toEpochMilli()

            val failure = withReadOnlyPushUrl { runCatching { gitSync.sync() }.exceptionOrNull() }

            assertEquals(SyncError.PushRejected, failure)
            assertEquals(SyncError.PushRejected, gitSync.syncState.value.error)
            assertEquals(EDIT_UNPUSHED, gitSync.syncState.value.status.unpushed)
            assertEquals(CLONE_TIME, gitSync.syncStatus().lastSyncTime)
            assertEquals(SyncError.PushRejected, gitSync.syncState.value.error)
            assertEquals(remoteHead, head(remote.directory))
            assertFalse(gitSync.syncState.value.syncing)
        }

    @Test
    fun `sync reports a failed push and keeps the unpushed commit when the push remote is ahead`() =
        runTest {
            gitSync.clone(remote.uri, repoDir.toPath())
            val pushRemote = remote.fork()
            setPushUrl(pushRemote.uri)
            pushRemote.publish("other.gpg", "remote edit", "remote edit")
            edit("local edit")
            clock.nowMs = SYNC_TIME.toEpochMilli()

            val failure = runCatching { gitSync.sync() }.exceptionOrNull()

            assertEquals(SyncError.RemoteAhead(GitCommand(GitOperation.PUSH, "origin")), failure)
            assertEquals(SyncError.RemoteAhead(GitCommand(GitOperation.PUSH, "origin")), gitSync.syncState.value.error)
            assertEquals(EDIT_UNPUSHED, gitSync.syncState.value.status.unpushed)
            assertEquals(CLONE_TIME, gitSync.syncStatus().lastSyncTime)
        }

    @Test
    fun `a clone of a missing repository reports a missing remote repository`() =
        runTest {
            val failure =
                runCatching { gitSync.clone(File(context.filesDir, "missing").toURI().toString(), repoDir.toPath()) }.exceptionOrNull()

            assertEquals(SyncError.RemoteNotFound, failure)
            assertFalse(repoDir.exists())
        }

    @Test
    fun `a clone into a folder that is not empty reports a clone failure and keeps the folder`() =
        runTest {
            File(repoDir, "notes.txt").apply { parentFile?.mkdirs() }.writeText("notes")

            val failure = runCatching { gitSync.clone(remote.uri, repoDir.toPath()) }.exceptionOrNull()

            assertEquals(SyncError.CloneFailure::class, failure?.let { it::class })
            assertEquals("notes", File(repoDir, "notes.txt").readText())
        }

    @Test
    fun `a clone of a remote that refuses the connection reports an unreachable remote`() =
        runTest {
            val failure =
                runCatching {
                    gitSync.clone(
                        "ssh://127.0.0.1:1/store.git",
                        repoDir.toPath(),
                        sshKeys.getSshKey(),
                    )
                }.exceptionOrNull()

            assertEquals(SyncError.RemoteUnreachable, failure)
            assertFalse(repoDir.exists())
        }

    @Test
    fun `a clone that the remote refuses without credentials reports an auth failure`() =
        runTest {
            val failure =
                withServerThatAsksForCredentials { url ->
                    runCatching { gitSync.clone(url, repoDir.toPath()) }.exceptionOrNull()
                }

            assertEquals(SyncError.AuthFailure, failure)
            assertFalse(repoDir.exists())
        }

    @Test
    fun `a clone shows and saves one time, and a new instance reads it`() =
        runTest {
            val tickingClock =
                object : Clock() {
                    private var next = CLONE_TIME.toEpochMilli()

                    override fun getZone(): ZoneId = ZoneOffset.UTC

                    override fun withZone(zone: ZoneId?): Clock = this

                    override fun instant(): Instant = Instant.ofEpochMilli(next++)
                }
            val cloning = remote.gitSync(tickingClock)

            cloning.clone(remote.uri, repoDir.toPath())

            assertEquals(CLONE_TIME, cloning.syncStatus().lastSyncTime)
            assertEquals(CLONE_TIME, remote.gitSync(clock).syncStatus().lastSyncTime)
        }

    @Test
    fun `a sync records its time and a new instance reads it`() =
        runTest {
            gitSync.clone(remote.uri, repoDir.toPath())
            clock.nowMs = SYNC_TIME.toEpochMilli()

            gitSync.sync()

            assertEquals(SYNC_TIME, gitSync.syncStatus().lastSyncTime)
            assertEquals(SYNC_TIME, remote.gitSync(clock).syncStatus().lastSyncTime)
        }

    @Test
    fun `a conflicting encrypted entry preserves the local commit until confirmed discard`() =
        runTest {
            gitSync.clone(remote.uri, repoDir.toPath())
            val local = edit("local edit")
            publishRemoteEdit(ALICE)

            val error = runCatching { gitSync.sync() }.exceptionOrNull()
            assertEquals(SyncError.Conflict(listOf("web/github.com/alice")), error)
            val snapshot = gitSync.syncState.value.status
            assertEquals(local.commitHash, snapshot.localCommit?.take(7))
            assertEquals(EDIT_UNPUSHED, snapshot.unpushed)
            setPushUrl("ssh://127.0.0.1:1/store.git")
            assertEquals(SyncError.RemoteUnreachable, runCatching { gitSync.pushOrSync() }.exceptionOrNull())
            assertEquals(error, gitSync.syncState.value.error)
            assertEquals("local edit", File(repoDir, ALICE).readText())
            Git.open(repoDir).use { assertTrue(it.status().call().isClean) }

            edit("another local edit")
            assertEquals(
                SyncError.DiscardRejected,
                runCatching { gitSync.discardUnpushed(snapshot) }.exceptionOrNull(),
            )
            assertEquals("another local edit", File(repoDir, ALICE).readText())

            assertEquals(listOf(ALICE_EDITED, ALICE_EDITED), gitSync.syncState.value.status.unpushed)
            clock.nowMs = SYNC_TIME.toEpochMilli()
            gitSync.discardUnpushed(gitSync.syncState.value.status)
            val final = gitSync.syncState.value
            assertEquals(head(remote.directory), final.status.localCommit)
            assertEquals(head(remote.directory), final.status.tracked?.commit)
            assertEquals(emptyList<UnpushedCommit>(), final.status.unpushed)
            assertEquals(null, final.error)
            assertTrue(final.status.isSynced)
            assertEquals(UnpushedCommitsDiscarded(SYNC_TIME), final.outcome)
            assertEquals(CLONE_TIME, final.status.lastSyncTime)
            assertEquals("remote edit", File(repoDir, ALICE).readText())
        }

    @Test
    fun `a new instance finds a conflict without the remote and can discard it`() =
        runTest {
            gitSync.clone(remote.uri, repoDir.toPath())
            edit("local edit")
            publishRemoteEdit(ALICE)
            runCatching { gitSync.sync() }
            setRemoteUrl("origin", "ssh://no-such-host.invalid/store.git")
            val restarted = remote.gitSync(clock)

            val status = restarted.syncStatus()

            assertEquals(ALICE_CONFLICT, restarted.syncState.value.error)
            restarted.discardUnpushed(status)
            assertEquals("remote edit", File(repoDir, ALICE).readText())
            restarted.syncStatus()
            assertEquals(null, restarted.syncState.value.error)
        }

    @Test
    fun `a new instance finds no conflict when the two branches changed different entries`() =
        runTest {
            gitSync.clone(remote.uri, repoDir.toPath())
            edit("local edit")
            publishRemoteEdit("other.gpg")
            Git.open(repoDir).use { it.fetch().call() }
            val restarted = remote.gitSync(clock)

            val status = restarted.syncStatus()

            assertEquals(null, restarted.syncState.value.error)
            assertEquals(EDIT_UNPUSHED, status.unpushed)
        }

    @Test
    fun `a sync that cannot fetch keeps the conflict`() =
        runTest {
            gitSync.clone(remote.uri, repoDir.toPath())
            edit("local edit")
            publishRemoteEdit(ALICE)
            runCatching { gitSync.sync() }
            setRemoteUrl("origin", "ssh://no-such-host.invalid/store.git")

            val failure = runCatching { gitSync.sync() }.exceptionOrNull()

            assertEquals(ALICE_CONFLICT, failure)
            assertEquals(ALICE_CONFLICT, gitSync.syncState.value.error)
        }

    @Test
    fun `a save waits until a running sync releases the repository`() =
        runTest {
            gitSync.clone(remote.uri, repoDir.toPath())
            assertSaveWaitsFor { gitSync.sync() }
        }

    @Test
    fun `a save waits until the sync that a push started releases the repository`() =
        runTest {
            gitSync.clone(remote.uri, repoDir.toPath())
            edit("earlier local edit")
            assertSaveWaitsFor { gitSync.pushOrSync() }
        }

    @Test
    fun `status without a clone is empty`() =
        runTest {
            assertEquals(SyncStatus(), gitSync.syncStatus())
        }

    @Test
    fun `clearing app preferences forgets the persisted last sync time`() =
        runTest {
            gitSync.clone(remote.uri, repoDir.toPath())

            remote.preferences.clearAll()

            assertEquals(null, remote.gitSync(clock).syncStatus().lastSyncTime)
        }

    @Test
    fun `sync reads the ssh key only when the git config remote url uses ssh`() =
        runTest {
            val sshGitSync = remote.gitSync(clock, sshKeyStore = SshKeyStoreImpl(UnreadableKeyStore(), UnreadableKeyStore()))
            sshGitSync.clone(remote.uri, repoDir.toPath())

            sshGitSync.sync()

            setRemoteUrl("origin", "ssh://127.0.0.1:1/store.git")
            val failure = runCatching { sshGitSync.sync() }.exceptionOrNull()

            assertEquals(SyncError.CommandFailed(GitCommand(GitOperation.FETCH, "origin")), failure)
        }

    @Test
    fun `sync reads the ssh key for a git@ url on a non-origin tracked remote`() =
        runTest {
            val sshGitSync = remote.gitSync(clock, sshKeyStore = SshKeyStoreImpl(UnreadableKeyStore(), UnreadableKeyStore()))
            sshGitSync.clone(remote.uri, repoDir.toPath())
            Git.open(repoDir).use { git ->
                val branch = git.repository.branch
                git.repository.config.apply {
                    setString("branch", branch, "remote", "upstream")
                    setString("remote", "upstream", "url", "git@127.0.0.1:alice/store.git")
                    save()
                }
            }

            val failure = runCatching { sshGitSync.sync() }.exceptionOrNull()

            assertEquals(SyncError.CommandFailed(GitCommand(GitOperation.FETCH, "upstream")), failure)
        }

    @Test
    fun `push reads the ssh key when the git config remote url uses ssh`() =
        runTest {
            val sshGitSync = remote.gitSync(clock, sshKeyStore = SshKeyStoreImpl(UnreadableKeyStore(), UnreadableKeyStore()))
            sshGitSync.clone(remote.uri, repoDir.toPath())
            sshGitSync.commitEdit(ALICE, ALICE_EDIT_MESSAGE) { _, _ ->
                EncryptedEdit("new ciphertext".toByteArray(), PersonIdent("Alice", "alice@example.com"))
            }
            setRemoteUrl("origin", "ssh://127.0.0.1:1/store.git")

            val failure = runCatching { sshGitSync.pushOrSync() }.exceptionOrNull()

            assertEquals(PUSH_FAILED, failure)
        }

    private suspend fun edit(ciphertext: String) =
        gitSync.commitEdit(ALICE, ALICE_EDIT_MESSAGE) { _, _ ->
            EncryptedEdit(ciphertext.toByteArray(), PersonIdent("Alice", "alice@example.com"))
        }

    private suspend fun insert(path: String) =
        gitSync.commitInsert(path, "Add given password.") { _, _ ->
            EncryptedEdit("ciphertext".toByteArray(), PersonIdent("Alice", "alice@example.com"))
        }

    /** Makes JGit fail to update the branch, as when another git process holds the lock. */
    private fun lockBranchRef() =
        Git.open(repoDir).use { git ->
            assertTrue(File(git.repository.directory, "${git.repository.fullBranch}.lock").createNewFile())
        }

    private fun assertRefLockFailure(failure: Throwable?) {
        assertEquals(ConcurrentRefUpdateException::class, failure?.let { it::class })
    }

    private inline fun <T> withSshServerThatIsNotGitHub(block: (url: String) -> T): T {
        val server =
            SshServer.setUpDefaultServer().apply {
                host = "127.0.0.1"
                keyPairProvider = SimpleGeneratorHostKeyProvider()
                start()
            }
        try {
            return block("ssh://127.0.0.1:${server.port}/store.git")
        } finally {
            server.stop(true)
        }
    }

    private inline fun <T> withServerThatAsksForCredentials(block: (url: String) -> T): T {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { exchange ->
            exchange.responseHeaders.add("WWW-Authenticate", "Basic realm=\"git\"")
            exchange.sendResponseHeaders(401, -1)
            exchange.close()
        }
        server.start()
        try {
            return block("http://127.0.0.1:${server.address.port}/store.git")
        } finally {
            server.stop(0)
        }
    }

    private suspend fun TestScope.assertSaveWaitsFor(sync: suspend () -> Unit) {
        publishRemoteEdit("other.gpg")
        val fetchChangedRef = CompletableDeferred<Unit>()
        val releaseFetch = CountDownLatch(1)
        val listener =
            Repository.getGlobalListenerList().addRefsChangedListener(
                RefsChangedListener { event ->
                    val isFetch = event.repository.directory == File(repoDir, ".git") && gitSync.syncState.value.syncing
                    if (isFetch && fetchChangedRef.complete(Unit)) {
                        check(releaseFetch.await(10, TimeUnit.SECONDS))
                    }
                },
            )
        val savePrepared = CompletableDeferred<Boolean>()
        try {
            val syncing = async { sync() }
            fetchChangedRef.await()
            val save =
                async {
                    gitSync.commitEdit(ALICE, ALICE_EDIT_MESSAGE) { root, _ ->
                        savePrepared.complete(File(root, "other.gpg").isFile)
                        EncryptedEdit("local edit".toByteArray(), PersonIdent("Alice", "alice@example.com"))
                    }
                }
            testScheduler.runCurrent()
            assertFalse(savePrepared.isCompleted)
            releaseFetch.countDown()
            syncing.await()
            assertFalse(gitSync.syncState.value.syncing)
            save.await()
            assertTrue(savePrepared.await())
            assertEquals(EDIT_UNPUSHED, gitSync.syncState.value.status.unpushed)
        } finally {
            releaseFetch.countDown()
            listener.remove()
        }
    }

    private suspend fun assertPushRejected(refusal: String) {
        gitSync.clone(remote.uri, repoDir.toPath())
        edit("local edit")
        val remoteHead = head(remote.directory)

        val failure = withReadOnlyPushUrl(refusal) { runCatching { gitSync.pushOrSync() }.exceptionOrNull() }

        assertEquals(SyncError.PushRejected, failure)
        assertEquals(SyncError.PushRejected, gitSync.syncState.value.error)
        assertEquals(EDIT_UNPUSHED, gitSync.syncState.value.status.unpushed)
        assertEquals(remoteHead, head(remote.directory))
    }

    /**
     * Sets the push url to a git daemon that serves a fetch and refuses each push.
     *
     * With no [refusal], the daemon refuses receive-pack. JGit then reports "push not permitted", the
     * same error as for a push with a read-only deploy key on GitHub. With a [refusal], the daemon
     * starts receive-pack and stops it with that message.
     */
    private inline fun <T> withReadOnlyPushUrl(
        refusal: String? = null,
        block: () -> T,
    ): T = withPushDaemon(receivePackOrReadOnly = refusal?.let { { advertiseRefsHook = RefusingHook(it) } }, block)

    private inline fun <T> withPushDaemon(
        noinline receivePackOrReadOnly: (ReceivePack.() -> Unit)?,
        block: () -> T,
    ): T {
        val served = FileRepositoryBuilder().setGitDir(remote.directory).build()
        val daemon =
            Daemon(InetSocketAddress("127.0.0.1", 0)).apply {
                setRepositoryResolver { _, _ -> served.apply { incrementOpen() } }
                if (receivePackOrReadOnly != null) {
                    getService("git-receive-pack").isEnabled = true
                    setReceivePackFactory { _, db -> ReceivePack(db).apply(receivePackOrReadOnly) }
                }
                start()
            }
        try {
            setPushUrl("git://127.0.0.1:${daemon.address.port}/store.git")
            return block()
        } finally {
            daemon.stopAndWait()
            served.close()
        }
    }

    private class FailingProtocol(
        private val failure: Exception,
    ) : TransportProtocol() {
        override fun getName() = "failing"

        override fun getSchemes() = setOf("failing")

        override fun getRequiredFields() = setOf(URIishField.HOST, URIishField.PATH)

        override fun open(
            uri: URIish,
            local: Repository?,
            remoteName: String?,
        ): Transport = throw TransportException("no connection", failure)
    }

    private class RefusingHook(
        private val refusal: String,
    ) : AdvertiseRefsHook {
        override fun advertiseRefs(uploadPack: UploadPack) = Unit

        override fun advertiseRefs(receivePack: ReceivePack): Unit = throw ServiceMayNotContinueException(refusal)
    }

    private fun setPushUrl(url: String) =
        Git.open(repoDir).use { git ->
            git.repository.config.apply {
                setString("remote", "origin", "pushurl", url)
                save()
            }
        }

    private fun setRemoteUrl(
        remoteName: String,
        url: String,
    ) = Git.open(repoDir).use { git ->
        git.repository.config.apply {
            setString("remote", remoteName, "url", url)
            save()
        }
    }

    private class UnreadableKeyStore : PlainCryptoStore {
        override fun exists(): Boolean = true

        override fun store(data: ByteArray) = Unit

        override fun get(): ByteArray = throw KeyStoreException("the keystore is locked")

        override fun delete() = Unit
    }

    private fun head(directory: File): String = Git.open(directory).use { it.repository.resolve("HEAD").name }

    private fun blob(
        git: Git,
        path: String,
    ) = git.repository
        .open(git.repository.resolve("HEAD:$path"))
        .bytes
        .decodeToString()

    private fun publishRemoteEdit(
        path: String,
        content: String = "remote edit",
    ) = remote.publish(path, content, "remote edit")

    private companion object {
        const val ALICE = "web/github.com/alice.gpg"
        const val ALICE_EDIT_MESSAGE = "Edit password for web/github.com/alice using editor."
        val CLONE_TIME: Instant = Instant.parse("2026-01-02T03:04:05Z")
        val SYNC_TIME: Instant = Instant.parse("2026-01-02T04:00:00Z")
        val ALICE_EDITED = UnpushedCommit(listOf(EntryChange("web/github.com/alice", EntryChangeAction.EDITED)))
        val EDIT_UNPUSHED = listOf(ALICE_EDITED)
        val ALICE_CONFLICT = SyncError.Conflict(listOf("web/github.com/alice"))
        val PUSH_FAILED = SyncError.CommandFailed(GitCommand(GitOperation.PUSH, "origin"))
    }
}
