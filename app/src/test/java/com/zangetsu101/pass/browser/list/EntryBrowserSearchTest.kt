// SPDX-License-Identifier: GPL-3.0-or-later
package com.zangetsu101.pass.browser.list

import android.content.Context
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.edit
import androidx.test.core.app.ApplicationProvider
import com.zangetsu101.pass.gitsync.ContextRepositoryLocation
import com.zangetsu101.pass.gitsync.GitSync
import com.zangetsu101.pass.gitsync.SyncResult
import com.zangetsu101.pass.gitsync.SyncState
import com.zangetsu101.pass.gitsync.SyncStatus
import com.zangetsu101.pass.gitsync.gitSyncDataStore
import com.zangetsu101.pass.passstore.PassStoreImpl
import com.zangetsu101.pass.preferences.AppPreferences
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import java.time.Instant

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class EntryBrowserSearchTest {
    private val testDispatcher = StandardTestDispatcher()
    private lateinit var context: Context
    private lateinit var repoDir: File
    private lateinit var store: PassStoreImpl
    private lateinit var preferences: AppPreferences
    private val gitSync = mockk<GitSync>()

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
        context = ApplicationProvider.getApplicationContext()
        runBlocking { context.gitSyncDataStore.edit { it.clear() } }
        repoDir = File(context.filesDir, "repo")
        repoDir.deleteRecursively()
        repoDir.mkdirs()
        store = PassStoreImpl(ContextRepositoryLocation(context), testDispatcher)
        val prefsFile = File(context.filesDir, "browser_search_test.preferences_pb").apply { delete() }
        preferences = AppPreferences(PreferenceDataStoreFactory.create { prefsFile })
        every { gitSync.syncState } returns MutableStateFlow(SyncState())
        coEvery { gitSync.syncStatus() } returns SyncStatus()
        coEvery { gitSync.sync() } returns SyncResult(emptyList(), emptyList(), Instant.now())
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun `the initial query applies once and a later search of the user stays`() =
        runTest(testDispatcher) {
            createGpgFile("example.com/alice.gpg")
            createGpgFile("bank.com/bob.gpg")
            store.buildIndex()

            val vm = EntryBrowserViewModel("example", store, gitSync, preferences, testDispatcher)
            advanceUntilIdle()
            assertEquals("example", vm.state.value.searchQuery)
            assertEquals(
                listOf("example.com/alice.gpg", "bank.com/bob.gpg"),
                vm.state.value.entries
                    .map { it.path },
            )

            vm.setSearchQuery("bank")
            createGpgFile("bank.com/carol.gpg")
            store.buildIndex()
            advanceUntilIdle()

            val paths =
                vm.state.value.entries
                    .map { it.path }
            assertEquals("bank", vm.state.value.searchQuery)
            assertEquals(setOf("bank.com/bob.gpg", "bank.com/carol.gpg"), paths.take(2).toSet())
            assertEquals("example.com/alice.gpg", paths.last())
        }

    private fun createGpgFile(relativePath: String) {
        val file = File(repoDir, relativePath)
        file.parentFile?.mkdirs()
        file.writeText("x")
    }
}
