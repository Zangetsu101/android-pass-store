// SPDX-License-Identifier: GPL-3.0-or-later
package com.zangetsu101.pass.gitsync

import com.zangetsu101.pass.testing.FakeGitSync
import org.junit.Before
import org.junit.Rule
import org.junit.rules.TemporaryFolder
import java.io.File

class FakeGitSyncContractTest : GitSyncContract() {
    @get:Rule val folder = TemporaryFolder()

    override lateinit var root: File
    override lateinit var git: GitSync

    @Before
    fun setUp() {
        root = folder.newFolder("repo")
        git = FakeGitSync(root).apply { seed(TRACKED, SEED.toByteArray()) }
    }
}
