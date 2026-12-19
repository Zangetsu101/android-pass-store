// SPDX-License-Identifier: GPL-3.0-or-later
package com.zangetsu101.pass.e2e

import android.content.Intent
import android.os.Bundle
import android.util.Log
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.lifecycleScope
import com.zangetsu101.pass.MainActivity
import com.zangetsu101.pass.gitsync.GitSync
import com.zangetsu101.pass.gitsync.RepositoryLocation
import com.zangetsu101.pass.gitsync.deleteRepoFolder
import com.zangetsu101.pass.keymanagement.gpg.GpgKeyStore
import com.zangetsu101.pass.keymanagement.ssh.SshKeyStore
import com.zangetsu101.pass.preferences.AppPreferences
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Named

private const val TAG = "E2eSeedActivity"
private const val DEFAULT_KEY_FILE = "test-key-auth.asc"
private const val DEFAULT_PASSPHRASE = "testpass"
private const val DEFAULT_REMOTE_URL = "git@github.com:Zangetsu101/pass-test-store.git"

@AndroidEntryPoint
class E2eSeedActivity : FragmentActivity() {
    @Inject lateinit var gpgKeyStore: GpgKeyStore

    @Inject lateinit var sshKeyStore: SshKeyStore

    @Inject lateinit var gitSync: GitSync

    @Inject lateinit var repository: RepositoryLocation

    @Inject lateinit var appPreferences: AppPreferences

    @Inject
    @Named("IoDispatcher")
    lateinit var ioDispatcher: CoroutineDispatcher

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val uri = intent?.data
        val keyFile = uri?.getQueryParameter("key")?.takeIf { it.isNotBlank() } ?: DEFAULT_KEY_FILE
        val useGpgAuth = uri?.getQueryParameter("useGpgAuth")?.toBooleanStrictOrNull() ?: true
        val passphrase = uri?.getQueryParameter("passphrase") ?: DEFAULT_PASSPHRASE
        val remoteUrl = uri?.getQueryParameter("remote")?.takeIf { it.isNotBlank() } ?: DEFAULT_REMOTE_URL

        lifecycleScope.launch {
            try {
                seedStore(keyFile, useGpgAuth, passphrase, remoteUrl)
                val mainIntent =
                    Intent(this@E2eSeedActivity, MainActivity::class.java).apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
                    }
                startActivity(mainIntent)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Failed to seed E2E store", e)
            } finally {
                finish()
            }
        }
    }

    private suspend fun seedStore(
        keyFile: String,
        useGpgAuth: Boolean,
        passphrase: String,
        remoteUrl: String,
    ) = withContext(ioDispatcher) {
        val armoredKey = assets.open("e2e/$keyFile").bufferedReader().use { it.readText() }
        gpgKeyStore.storeImportedGpgKey(armoredKey)
        appPreferences.setGpgImported(true)

        if (useGpgAuth) {
            val authSubkey = requireNotNull(gpgKeyStore.findAuthSubkey()) { "No auth subkey in $keyFile" }
            val seed = gpgKeyStore.extractAuthSubkeySeed(passphrase, authSubkey.keyId)
            val pubKey = sshKeyStore.importEd25519Seed(seed)
            appPreferences.setSshPublicKey(pubKey)
            appPreferences.setSshKeySource("gpg_auth")
        } else {
            val pubKey = sshKeyStore.generateSshKey()
            appPreferences.setSshPublicKey(pubKey)
            appPreferences.setSshKeySource("device")
        }

        val repoDir = repository.directory()
        deleteRepoFolder(repoDir)
        gitSync.clone(remoteUrl, repoDir.toPath(), sshKeyStore.getSshKey())
        appPreferences.setRemoteUrl(remoteUrl)
    }
}
