// SPDX-License-Identifier: GPL-3.0-or-later
package com.zangetsu101.pass.gitsync

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File

/** Runs [GitSyncContract] against JGit, with a local bare repo as the remote. */
@RunWith(RobolectricTestRunner::class)
class GitSyncImplContractTest : GitSyncContract() {
    private lateinit var context: Context
    private lateinit var remote: LocalRemote

    override lateinit var root: File
    override lateinit var git: GitSync

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        remote = LocalRemote(context)
        remote.publish(TRACKED, SEED, "seed")
        root = File(context.filesDir, "repo")
        git = remote.gitSync()
        runBlocking { git.clone(remote.uri, root.toPath()) }
    }

    @After
    fun tearDown() {
        try {
            runBlocking { context.gitSyncDataStore.edit { it.clear() } }
            root.deleteRecursively()
        } finally {
            remote.close()
        }
    }
}
