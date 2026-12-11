// SPDX-License-Identifier: GPL-3.0-or-later
package com.zangetsu101.pass.gitsync

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.test.core.app.ApplicationProvider
import com.zangetsu101.pass.decryption.ciphertextDigest
import com.zangetsu101.pass.keymanagement.gpg.GpgKeyStore
import com.zangetsu101.pass.keymanagement.gpg.PublicKeySource
import com.zangetsu101.pass.keymanagement.ssh.SshKeyStore
import com.zangetsu101.pass.passstore.EntryPath
import com.zangetsu101.pass.passstore.EntryWriter
import com.zangetsu101.pass.passstore.InsertPathCheck
import com.zangetsu101.pass.passstore.PassStoreImpl
import io.mockk.every
import io.mockk.mockk
import io.mockk.spyk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import org.bouncycastle.openpgp.PGPPublicKeyRing
import org.eclipse.jgit.api.Git
import org.eclipse.jgit.events.RefsChangedListener
import org.eclipse.jgit.lib.PersonIdent
import org.eclipse.jgit.storage.file.FileBasedConfig
import org.eclipse.jgit.util.FS
import org.eclipse.jgit.util.SystemReader
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.pgpainless.PGPainless
import org.robolectric.RobolectricTestRunner
import java.io.File
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
class GitSyncImplTest {
    private lateinit var originalSystemReader: SystemReader
    private lateinit var bareRepo: File
    private lateinit var context: Context
    private lateinit var gitSync: GitSyncImpl
    private lateinit var repoDir: File

    @Before
    fun setup() {
        context = ApplicationProvider.getApplicationContext()
        originalSystemReader = SystemReader.getInstance()
        val emptyConfig = FileBasedConfig(File(context.cacheDir, "isolated-git-config"), FS.DETECTED)
        SystemReader.setInstance(
            spyk(originalSystemReader) {
                every { userConfig } returns emptyConfig
                every { systemConfig } returns emptyConfig
                every { jGitConfig } returns emptyConfig
            },
        )
        val sshKeyStore = mockk<SshKeyStore>(relaxed = true)
        every { sshKeyStore.exists() } returns false
        gitSync = GitSyncImpl(context, sshKeyStore)
        repoDir = File(context.filesDir, "repo")

        // Bare repo = simulated remote
        bareRepo = Files.createTempDirectory("bare_repo").toFile()
        Git
            .init()
            .setDirectory(bareRepo)
            .setBare(true)
            .call()
            .close()

        // Seed it with an initial commit
        val tempWork = Files.createTempDirectory("seed_work").toFile()
        val seedGit =
            Git
                .cloneRepository()
                .setURI(bareRepo.toURI().toString())
                .setDirectory(tempWork)
                .call()
        File(tempWork, "web/github.com/alice.gpg")
            .also { it.parentFile.mkdirs() }
            .writeText("dummy encrypted content")
        seedGit.add().addFilepattern(".").call()
        seedGit
            .commit()
            .setMessage("initial")
            .setAuthor("test", "test@test.com")
            .call()
        seedGit.push().call()
        seedGit.close()
        tempWork.deleteRecursively()
    }

    @After
    fun teardown() {
        try {
            runBlocking { context.gitSyncDataStore.edit { it.clear() } }
            bareRepo.deleteRecursively()
            repoDir.deleteRecursively()
            File(context.filesDir, "custom-repo").deleteRecursively()
        } finally {
            SystemReader.setInstance(originalSystemReader)
        }
    }

    @Test
    fun `deleting entries refreshes the index and pushes only the removals`() =
        runTest {
            val privatePath = "web/github.com/alice.gpg"
            val sharedPath = "shared/bob.gpg"
            val recipients = "alice@example.com\nbob@example.com\n"
            publishRemoteEdit(sharedPath)
            publishRemoteEdit("shared/.gpg-id", recipients)
            gitSync.clone(bareRepo.toURI().toString(), repoDir.toPath())
            File(repoDir, "unrelated.gpg").writeText("unrelated")
            Git.open(repoDir).use { it.add().addFilepattern("unrelated.gpg").call() }

            val ring =
                PGPainless
                    .getInstance()
                    .generateKey()
                    .modernKeyRing("Alice Example <alice@example.com>")
                    .pgpSecretKeyRing
            val keyStore = mockk<GpgKeyStore>()
            every { keyStore.publicKeySource() } returns
                PublicKeySource(PGPPublicKeyRing(ring.publicKeys.asSequence().toList()), emptySet())
            val store = PassStoreImpl(ContextRepositoryLocation(context), Dispatchers.IO)
            store.buildIndex()
            coroutineScope {
                val writer = EntryWriter(ContextRepositoryLocation(context), gitSync, store, keyStore, this, Dispatchers.IO)
                for (path in listOf(privatePath, sharedPath)) {
                    val entry = store.index.value.single { it.path == path }
                    writer.delete(entry, entry.encryptedFile.readBytes().ciphertextDigest())
                    assertFalse(entry.encryptedFile.exists())
                    assertFalse(store.index.value.any { it.path == path })
                }
            }

            assertFalse(File(repoDir, "web/github.com").exists())
            assertFalse("web/github.com" in store.folders.value)
            assertEquals(recipients, File(repoDir, "shared/.gpg-id").readText())
            assertTrue("shared" in store.folders.value)
            Git.open(repoDir).use { assertTrue("unrelated.gpg" in it.status().call().added) }

            Git.open(bareRepo).use { git ->
                val commits =
                    git
                        .log()
                        .setMaxCount(2)
                        .call()
                        .toList()
                assertEquals(
                    listOf("Remove shared/bob from store.", "Remove web/github.com/alice from store."),
                    commits.map { it.fullMessage },
                )
                for (commit in commits) {
                    assertEquals("Alice Example", commit.authorIdent.name)
                    assertEquals("alice@example.com", commit.authorIdent.emailAddress)
                    assertEquals(commit.authorIdent, commit.committerIdent)
                    assertEquals(null, commit.rawGpgSignature)
                }
                assertEquals(null, git.repository.resolve("HEAD:$privatePath"))
                assertEquals(null, git.repository.resolve("HEAD:$sharedPath"))
                assertEquals(null, git.repository.resolve("HEAD:unrelated.gpg"))
                assertNotNull(git.repository.resolve("HEAD:shared/.gpg-id"))
            }
        }

    @Test
    fun `a failed delete restores the entry and its index record`() =
        runTest {
            gitSync.clone(bareRepo.toURI().toString(), repoDir.toPath())
            val path = "web/github.com/alice.gpg"
            Git.open(repoDir).use { git ->
                val originalHead = git.repository.resolve("HEAD")
                val refLock = File(git.repository.directory, "${git.repository.fullBranch}.lock")
                assertTrue(refLock.createNewFile())
                try {
                    val result =
                        runCatching {
                            gitSync.commitDelete(path, "Remove web/github.com/alice from store.") {
                                PersonIdent("Alice", "alice@example.com")
                            }
                        }
                    assertTrue(result.isFailure)
                } finally {
                    refLock.delete()
                }
                assertEquals(originalHead, git.repository.resolve("HEAD"))
                assertEquals("dummy encrypted content", File(repoDir, path).readText())
                assertTrue(git.status().call().isClean)
            }
        }

    @Test
    fun `commit and push update only the edited entry with the imported identity`() =
        runTest {
            val customDir = File(context.filesDir, "custom-repo")
            gitSync.clone(bareRepo.toURI().toString(), customDir.toPath())
            val path = "web/github.com/alice.gpg"
            Git.open(customDir).use { git ->
                File(customDir, "unrelated.gpg").writeText("unrelated")
                git.add().addFilepattern("unrelated.gpg").call()
            }

            val commit =
                gitSync.commitEdit(path, "Edit password for web/github.com/alice using editor.") { root, original ->
                    assertEquals(customDir, root)
                    assertEquals("dummy encrypted content", original.decodeToString())
                    EncryptedEdit("new ciphertext".toByteArray(), PersonIdent("Alice", "alice@example.com"))
                }
            assertEquals(1, gitSync.syncState.value.status.unpushed.size)
            gitSync.push()
            assertTrue(
                gitSync.syncState.value.status.unpushed
                    .isEmpty(),
            )

            Git.open(bareRepo).use { git ->
                val head =
                    git
                        .log()
                        .setMaxCount(1)
                        .call()
                        .first()
                assertEquals(commit.commitHash, head.name.take(7))
                assertEquals("Edit password for web/github.com/alice using editor.", head.fullMessage)
                assertEquals("Alice", head.authorIdent.name)
                assertEquals("alice@example.com", head.authorIdent.emailAddress)
                assertEquals(null, head.rawGpgSignature)
                assertEquals(
                    "new ciphertext",
                    git.repository
                        .open(git.repository.resolve("HEAD:$path"))
                        .bytes
                        .decodeToString(),
                )
                assertEquals(null, git.repository.resolve("HEAD:unrelated.gpg"))
            }
            Git.open(customDir).use { assertTrue("unrelated.gpg" in it.status().call().added) }
            val indexedEntry = PassStoreImpl(ContextRepositoryLocation(context), Dispatchers.IO).buildIndex().first { it.path == path }
            assertEquals(File(customDir, path), indexedEntry.encryptedFile)
        }

    @Test
    fun `the insert path check finds a free path, an existing entry and a case conflict in the repository`() =
        runTest {
            publishRemoteEdit(".gpg-id", "alice@example.com\n")
            gitSync.clone(bareRepo.toURI().toString(), repoDir.toPath())
            val ring =
                PGPainless
                    .getInstance()
                    .generateKey()
                    .modernKeyRing("Alice Example <alice@example.com>")
                    .pgpSecretKeyRing
            val keyStore = mockk<GpgKeyStore>()
            every { keyStore.publicKeySource() } returns
                PublicKeySource(PGPPublicKeyRing(ring.publicKeys.asSequence().toList()), emptySet())
            val writer = EntryWriter(ContextRepositoryLocation(context), gitSync, mockk(), keyStore, this, Dispatchers.IO)

            assertEquals(InsertPathCheck.Available, writer.checkInsertPath(EntryPath("web/github.com/bob")))
            val existing = writer.checkInsertPath(EntryPath("web/github.com/alice"))
            assertTrue(existing is InsertPathCheck.Existing)
            assertTrue(
                File(repoDir, "web/github.com/alice.gpg")
                    .readBytes()
                    .ciphertextDigest()
                    .contentEquals((existing as InsertPathCheck.Existing).digest),
            )
            val conflict = writer.checkInsertPath(EntryPath("web/GitHub.com/bob"))
            assertTrue("$conflict", conflict is InsertPathCheck.Unavailable)
            assertEquals(
                "\"GitHub.com\" conflicts with \"github.com\" on Windows",
                (conflict as InsertPathCheck.Unavailable).message,
            )
        }

    @Test
    fun `insert creates missing folders and commits the entry`() =
        runTest {
            gitSync.clone(bareRepo.toURI().toString(), repoDir.toPath())
            val path = "new/example.com/alice.gpg"
            gitSync.commitInsert(path, "Add given password.") { _, original ->
                assertEquals(null, original)
                EncryptedEdit("ciphertext".toByteArray(), PersonIdent("Alice", "alice@example.com"))
            }
            assertEquals("ciphertext", File(repoDir, path).readText())
            Git.open(repoDir).use { git ->
                assertEquals(
                    "Add given password.",
                    git
                        .log()
                        .call()
                        .first()
                        .fullMessage,
                )
                assertTrue(git.status().call().isClean)
            }
        }

    @Test
    fun `insert replaces an existing entry with the given commit message`() =
        runTest {
            gitSync.clone(bareRepo.toURI().toString(), repoDir.toPath())
            val path = "web/github.com/alice.gpg"
            gitSync.commitInsert(path, "Add given password.") { _, original ->
                assertEquals("dummy encrypted content", original?.decodeToString())
                EncryptedEdit("replacement".toByteArray(), PersonIdent("Alice", "alice@example.com"))
            }
            assertEquals("replacement", File(repoDir, path).readText())
            Git.open(repoDir).use { git ->
                assertEquals(
                    "Add given password.",
                    git
                        .log()
                        .call()
                        .first()
                        .fullMessage,
                )
                assertTrue(git.status().call().isClean)
            }
        }

    @Test
    fun `insert rejects paths that differ only in case from an existing file or folder`() =
        runTest {
            gitSync.clone(bareRepo.toURI().toString(), repoDir.toPath())
            val originalHead = Git.open(repoDir).use { it.repository.resolve("HEAD") }

            for (path in listOf("web/github.com/Alice.gpg", "web/GitHub.com/bob.gpg")) {
                val failure =
                    runCatching {
                        gitSync.commitInsert(path, "Add given password.") { _, _ ->
                            EncryptedEdit("ciphertext".toByteArray(), PersonIdent("Alice", "alice@example.com"))
                        }
                    }.exceptionOrNull()

                assertTrue("$path: $failure", failure is SyncError.EditRejected)
            }
            Git.open(repoDir).use { git ->
                assertEquals(originalHead, git.repository.resolve("HEAD"))
                assertTrue(git.status().call().isClean)
            }
        }

    @Test
    fun `insert rejects a case conflict with a tracked entry that is missing from disk`() =
        runTest {
            gitSync.clone(bareRepo.toURI().toString(), repoDir.toPath())
            val trackedPath = "web/github.com/alice.gpg"
            val newPath = "web/github.com/Alice.gpg"
            assertTrue(File(repoDir, trackedPath).delete())

            Git.open(repoDir).use { git ->
                val originalHead = git.repository.resolve("HEAD")
                git
                    .rm()
                    .setCached(true)
                    .addFilepattern(trackedPath)
                    .call()
                val failure =
                    runCatching {
                        gitSync.commitInsert(newPath, "Add given password.") { _, _ ->
                            EncryptedEdit("ciphertext".toByteArray(), PersonIdent("Alice", "alice@example.com"))
                        }
                    }.exceptionOrNull()

                assertTrue("$newPath: $failure", failure is SyncError.EditRejected)
                assertEquals(originalHead, git.repository.resolve("HEAD"))
                assertEquals(setOf(trackedPath), git.status().call().removed)
                assertFalse(File(repoDir, newPath).exists())
            }
        }

    @Test
    fun `a failed insert removes the new file and folders`() =
        runTest {
            gitSync.clone(bareRepo.toURI().toString(), repoDir.toPath())
            Git.open(repoDir).use { git ->
                val refLock = File(git.repository.directory, "${git.repository.fullBranch}.lock")
                assertTrue(refLock.createNewFile())
                try {
                    val result =
                        runCatching {
                            gitSync.commitInsert("new/example.com/alice.gpg", "Add given password.") { _, _ ->
                                EncryptedEdit("ciphertext".toByteArray(), PersonIdent("Alice", "alice@example.com"))
                            }
                        }
                    assertTrue(result.isFailure)
                } finally {
                    refLock.delete()
                }
                assertFalse(File(repoDir, "new").exists())
                assertTrue(git.status().call().isClean)
            }
        }

    @Test
    fun `a failed commit restores the entry and its index record`() =
        runTest {
            gitSync.clone(bareRepo.toURI().toString(), repoDir.toPath())
            val path = "web/github.com/alice.gpg"
            Git.open(repoDir).use { git ->
                val originalHead = git.repository.resolve("HEAD")
                val refLock = File(git.repository.directory, "${git.repository.fullBranch}.lock")
                assertTrue(refLock.createNewFile())
                try {
                    val result =
                        runCatching {
                            gitSync.commitEdit(path, "Edit password for web/github.com/alice using editor.") { _, _ ->
                                EncryptedEdit("new ciphertext".toByteArray(), PersonIdent("Alice", "alice@example.com"))
                            }
                        }
                    assertTrue(result.isFailure)
                } finally {
                    refLock.delete()
                }
                assertEquals(originalHead, git.repository.resolve("HEAD"))
                assertEquals("dummy encrypted content", File(repoDir, path).readText())
                assertTrue(git.status().call().isClean)
            }
        }

    @Test
    fun `a failed push leaves the edit commit local`() =
        runTest {
            gitSync.clone(bareRepo.toURI().toString(), repoDir.toPath())
            val originalRemoteHead = Git.open(bareRepo).use { it.repository.resolve("HEAD") }
            val commit =
                gitSync.commitEdit("web/github.com/alice.gpg", "Edit password for web/github.com/alice using editor.") { _, _ ->
                    EncryptedEdit("new ciphertext".toByteArray(), PersonIdent("Alice", "alice@example.com"))
                }
            Git.open(repoDir).use { git ->
                git.repository.config.apply {
                    setString("remote", "origin", "pushurl", File(context.filesDir, "missing").toURI().toString())
                    save()
                }
            }

            assertEquals(1, gitSync.syncState.value.status.unpushed.size)
            assertTrue(runCatching { gitSync.push() }.isFailure)
            assertEquals(1, gitSync.syncState.value.status.unpushed.size)
            assertEquals(null, gitSync.syncState.value.error)

            Git.open(repoDir).use {
                assertEquals(
                    commit.commitHash,
                    it.repository
                        .resolve("HEAD")
                        .name
                        .take(7),
                )
            }
            Git.open(bareRepo).use { assertEquals(originalRemoteHead, it.repository.resolve("HEAD")) }
        }

    @Test
    fun `clone creates working copy from file-url bare repo`() =
        runTest {
            gitSync.clone(bareRepo.toURI().toString(), repoDir.toPath())

            assertTrue("Git dir should exist", File(repoDir, ".git").exists())
            assertTrue("Entry should be present", File(repoDir, "web/github.com/alice.gpg").exists())
        }

    @Test
    fun `sync with no changes returns no new or removed entries`() =
        runTest {
            gitSync.clone(bareRepo.toURI().toString(), repoDir.toPath())

            val result = gitSync.sync()

            assertTrue(result.newEntries.isEmpty())
            assertTrue(result.removedEntries.isEmpty())
            assertNotNull(result.lastSyncTime)
        }

    @Test
    fun `sync fast-forwards and lists the new entry`() =
        runTest {
            gitSync.clone(bareRepo.toURI().toString(), repoDir.toPath())

            // Push a new entry to bare repo
            val tempWork = Files.createTempDirectory("push_work").toFile()
            val pushGit =
                Git
                    .cloneRepository()
                    .setURI(bareRepo.toURI().toString())
                    .setDirectory(tempWork)
                    .call()
            File(tempWork, "web/example.com/bob.gpg")
                .also { it.parentFile.mkdirs() }
                .writeText("dummy")
            pushGit.add().addFilepattern(".").call()
            pushGit
                .commit()
                .setMessage("add bob")
                .setAuthor("test", "test@test.com")
                .call()
            pushGit.push().call()
            pushGit.close()
            tempWork.deleteRecursively()

            val result = gitSync.sync()

            assertTrue(result.newEntries.any { it.contains("bob.gpg") })
            assertTrue(result.removedEntries.isEmpty())
        }

    @Test
    fun `sync rebases split history and pushes both changes`() =
        runTest {
            gitSync.clone(bareRepo.toURI().toString(), repoDir.toPath())

            // Diverge local repo
            val localGit = Git.open(repoDir)
            localGit.repository.config.apply {
                setBoolean("pull", null, "rebase", true)
                save()
            }
            File(repoDir, "local_only.gpg").writeText("local")
            localGit.add().addFilepattern(".").call()
            localGit
                .commit()
                .setMessage("local diverge")
                .setAuthor("test", "test@test.com")
                .call()
            val localHead = localGit.repository.resolve("HEAD").name
            localGit.close()

            // Push a different commit to remote
            val tempWork = Files.createTempDirectory("diverge_work").toFile()
            val pushGit =
                Git
                    .cloneRepository()
                    .setURI(bareRepo.toURI().toString())
                    .setDirectory(tempWork)
                    .call()
            File(tempWork, "remote_only.gpg").writeText("remote")
            pushGit.add().addFilepattern(".").call()
            pushGit
                .commit()
                .setMessage("remote diverge")
                .setAuthor("test", "test@test.com")
                .call()
            pushGit.push().call()
            pushGit.close()
            tempWork.deleteRecursively()

            gitSync.sync()

            val status = gitSync.syncStatus()
            assertTrue(localHead != status.localCommit)
            assertEquals(status.upstreamCommit, status.localCommit)
            assertTrue(status.unpushed.isEmpty())
            Git.open(bareRepo).use { remote ->
                assertEquals(listOf("local diverge", "remote diverge", "initial"), remote.log().call().map { it.shortMessage })
            }
        }

    @Test
    fun `syncStatus reflects last sync timestamp`() =
        runTest {
            gitSync.clone(bareRepo.toURI().toString(), repoDir.toPath())
            gitSync.sync()

            val status = gitSync.syncStatus()

            assertNotNull(status.lastSyncTime)
        }

    @Test
    fun `a conflicting encrypted entry preserves the local commit until confirmed discard`() =
        runTest {
            gitSync.clone(bareRepo.toURI().toString(), repoDir.toPath())
            val path = "web/github.com/alice.gpg"
            val local =
                gitSync.commitEdit(path, "Edit password for web/github.com/alice using editor.") { _, _ ->
                    EncryptedEdit("local edit".toByteArray(), PersonIdent("Alice", "alice@example.com"))
                }
            publishRemoteEdit(path)

            val error = runCatching { gitSync.sync() }.exceptionOrNull()
            assertEquals(SyncError.Conflict(listOf("web/github.com/alice")), error)
            val snapshot = gitSync.syncState.value.status
            assertTrue(gitSync.syncState.value.error is SyncError.Conflict)
            assertEquals(local.commitHash, snapshot.localCommit?.take(7))
            assertEquals(listOf(EntryChange("web/github.com/alice", EntryChangeAction.EDITED)), snapshot.discardPaths)
            assertEquals(listOf("web/github.com/alice"), snapshot.unpushed.single().paths)
            assertTrue(runCatching { gitSync.push() }.isFailure)
            assertEquals(error, gitSync.syncState.value.error)
            assertTrue(gitSync.syncState.value.error is SyncError.Conflict)
            assertEquals("local edit", File(repoDir, path).readText())
            Git.open(repoDir).use { assertTrue(it.status().call().isClean) }

            gitSync.commitEdit(path, "Edit password for web/github.com/alice using editor.") { _, _ ->
                EncryptedEdit("another local edit".toByteArray(), PersonIdent("Alice", "alice@example.com"))
            }
            assertTrue(runCatching { gitSync.discardUnpushed(snapshot) }.exceptionOrNull() is SyncError.RecoveryFailure)
            assertEquals("another local edit", File(repoDir, path).readText())

            gitSync.discardUnpushed(gitSync.syncState.value.status)
            val final = gitSync.syncState.value
            assertEquals(final.status.upstreamCommit, final.status.localCommit)
            assertTrue(final.status.unpushed.isEmpty())
            assertEquals(null, final.error)
            assertTrue(final.status.isSynced)
            assertEquals(snapshot.lastSyncTime, final.status.lastSyncTime)
            assertFalse(final.completed)
            assertEquals("remote edit", File(repoDir, path).readText())
        }

    @Test
    fun `a save waits until a running sync releases the repository`() =
        runTest {
            gitSync.clone(bareRepo.toURI().toString(), repoDir.toPath())
            publishRemoteEdit("other.gpg")
            val fetchChangedRef = CompletableDeferred<Unit>()
            val releaseFetch = CountDownLatch(1)
            val listener =
                org.eclipse.jgit.lib.Repository.getGlobalListenerList().addRefsChangedListener(
                    RefsChangedListener { event ->
                        if (event.repository.directory == File(repoDir, ".git") && fetchChangedRef.complete(Unit)) {
                            check(releaseFetch.await(10, TimeUnit.SECONDS))
                        }
                    },
                )
            val path = "web/github.com/alice.gpg"
            val savePrepared = CompletableDeferred<Boolean>()
            try {
                val sync = async { gitSync.sync() }
                fetchChangedRef.await()
                val save =
                    async {
                        gitSync.commitEdit(path, "Edit password for web/github.com/alice using editor.") { root, _ ->
                            savePrepared.complete(File(root, "other.gpg").isFile)
                            EncryptedEdit("local edit".toByteArray(), PersonIdent("Alice", "alice@example.com"))
                        }
                    }
                testScheduler.runCurrent()
                assertFalse(savePrepared.isCompleted)
                releaseFetch.countDown()
                sync.await()
                save.await()
                assertTrue(savePrepared.await())
                assertEquals(1, gitSync.syncState.value.status.unpushed.size)
            } finally {
                releaseFetch.countDown()
                listener.remove()
            }
        }

    @Test
    fun `status without a clone is empty`() =
        runTest {
            assertEquals(SyncStatus(), gitSync.syncStatus())
        }

    private fun publishRemoteEdit(
        path: String,
        content: String = "remote edit",
    ) {
        val work = Files.createTempDirectory("remote_edit").toFile()
        try {
            Git.cloneRepository().setURI(bareRepo.toURI().toString()).setDirectory(work).call().use { git ->
                val entry = File(work, path)
                entry.parentFile?.mkdirs()
                entry.writeText(content)
                git.add().addFilepattern(path).call()
                git
                    .commit()
                    .setMessage("remote edit")
                    .setAuthor("test", "test@test.com")
                    .call()
                git.push().call()
            }
        } finally {
            work.deleteRecursively()
        }
    }
}
