// SPDX-License-Identifier: GPL-3.0-or-later
package com.zangetsu101.pass.gitsync

import android.content.Context
import com.zangetsu101.pass.keymanagement.ssh.SshKeyStoreImpl
import com.zangetsu101.pass.testing.InMemoryCryptoStore
import io.mockk.every
import io.mockk.spyk
import org.eclipse.jgit.api.Git
import org.eclipse.jgit.storage.file.FileBasedConfig
import org.eclipse.jgit.transport.RefSpec
import org.eclipse.jgit.util.FS
import org.eclipse.jgit.util.SystemReader
import java.io.File
import java.nio.file.Files
import java.time.Clock

/**
 * A bare repo in a temp folder that acts as the remote for [GitSyncImpl].
 * While it is open, JGit ignores the git config of the user and of the system. Call [close] after each test.
 */
internal class LocalRemote(
    private val context: Context,
) {
    private val originalSystemReader = SystemReader.getInstance()
    private val forks = mutableListOf<LocalRemote>()
    val directory: File = Files.createTempDirectory("bare_repo").toFile()
    val uri: String get() = directory.toURI().toString()

    init {
        val emptyConfig = FileBasedConfig(File(context.cacheDir, "isolated-git-config"), FS.DETECTED)
        SystemReader.setInstance(
            spyk(originalSystemReader) {
                every { userConfig } returns emptyConfig
                every { systemConfig } returns emptyConfig
                every { jGitConfig } returns emptyConfig
            },
        )
        Git
            .init()
            .setDirectory(directory)
            .setBare(true)
            .call()
            .close()
    }

    /** A [GitSyncImpl] with no SSH key. It can reach only a local remote. */
    fun gitSync(clock: Clock = Clock.systemUTC()) =
        GitSyncImpl(context, SshKeyStoreImpl(InMemoryCryptoStore(), InMemoryCryptoStore()), clock)

    /** Commits [content] at [path] from another clone and pushes it. */
    fun publish(
        path: String,
        content: String,
        message: String,
    ) = commit(message) { work ->
        File(work, path).apply { parentFile?.mkdirs() }.writeText(content)
    }

    /** Runs [change] in another clone, then commits and pushes all its changes. */
    fun commit(
        message: String,
        change: (work: File) -> Unit,
    ) {
        val work = Files.createTempDirectory("remote_edit").toFile()
        try {
            Git.cloneRepository().setURI(uri).setDirectory(work).call().use { git ->
                change(work)
                git.add().addFilepattern(".").call()
                git
                    .add()
                    .setUpdate(true)
                    .addFilepattern(".")
                    .call()
                git
                    .commit()
                    .setMessage(message)
                    .setAuthor("test", "test@test.com")
                    .call()
                git.push().call()
            }
        } finally {
            work.deleteRecursively()
        }
    }

    /** A new remote with the same branches. [close] closes it too. */
    fun fork(): LocalRemote =
        LocalRemote(context).also { fork ->
            forks += fork
            Git.open(directory).use {
                it
                    .push()
                    .setRemote(fork.uri)
                    .setPushAll()
                    .call()
            }
        }

    /** Replaces the branch with one commit that has no parent in common with the old history. */
    fun replaceHistory(
        path: String,
        content: String,
    ) {
        val branch = Git.open(directory).use { it.repository.fullBranch }
        val work = Files.createTempDirectory("remote_history").toFile()
        try {
            Git.init().setDirectory(work).call().use { git ->
                File(work, path).apply { parentFile?.mkdirs() }.writeText(content)
                git.add().addFilepattern(path).call()
                git
                    .commit()
                    .setMessage("new history")
                    .setAuthor("test", "test@test.com")
                    .call()
                git
                    .push()
                    .setRemote(uri)
                    .setRefSpecs(RefSpec("+HEAD:$branch"))
                    .call()
            }
        } finally {
            work.deleteRecursively()
        }
    }

    fun close() {
        forks.asReversed().forEach(LocalRemote::close)
        directory.deleteRecursively()
        SystemReader.setInstance(originalSystemReader)
    }
}
