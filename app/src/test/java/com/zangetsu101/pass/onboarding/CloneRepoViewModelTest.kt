// SPDX-License-Identifier: GPL-3.0-or-later
package com.zangetsu101.pass.onboarding

import com.zangetsu101.pass.keymanagement.gpg.GpgKeyStoreImpl
import com.zangetsu101.pass.testing.GPG_AUTH_SUBKEY
import com.zangetsu101.pass.testing.GPG_KEY_CREATED
import com.zangetsu101.pass.testing.GPG_PASSPHRASE
import com.zangetsu101.pass.testing.InMemoryCryptoStore
import com.zangetsu101.pass.testing.armoredKey
import com.zangetsu101.pass.testing.testAppPreferences
import com.zangetsu101.pass.testing.testSshKeyStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

// The ssh keys of the first and the second key that testSshKeyStore() makes.
private const val FIRST_DEVICE_KEY = "ssh-ed25519 AAAAC3NzaC1lZDI1NTE5AAAAIIqI4910CfGV/VLbLTy6XXLKZwm/HZQSG/N0iAG0D29c"
private const val SECOND_DEVICE_KEY = "ssh-ed25519 AAAAC3NzaC1lZDI1NTE5AAAAIIE5dw6ofRdfVqNUZsNMfszLjYqRtO43ol32D1uPybOU"

@OptIn(ExperimentalCoroutinesApi::class)
class CloneRepoViewModelTest {
    private val testDispatcher = UnconfinedTestDispatcher()

    @TempDir
    lateinit var tempDir: File

    @BeforeEach
    fun setup() {
        Dispatchers.setMain(testDispatcher)
    }

    @AfterEach
    fun teardown() {
        Dispatchers.resetMain()
    }

    private inner class CloneRepoFixture(
        scope: TestScope,
        authSubkey: Boolean = false,
    ) {
        val preferences = scope.testAppPreferences(tempDir)
        private val gpgKeyStore =
            GpgKeyStoreImpl(InMemoryCryptoStore()).apply {
                storeImportedGpgKey(armoredKey(authSubkeyDates = if (authSubkey) listOf(GPG_KEY_CREATED) else emptyList()))
            }
        val viewModel = CloneRepoViewModel(testSshKeyStore(), gpgKeyStore, preferences, testDispatcher)

        suspend fun sshPublicKey() = preferences.sshPublicKey.first()

        suspend fun sshKeySource() = preferences.sshKeySource.first()
    }

    @Test
    fun `a gpg key without an auth subkey makes and saves a device key`() =
        runTest(testDispatcher) {
            val fixture = CloneRepoFixture(this)
            advanceUntilIdle()

            assertEquals(KeyResolution.DeviceOnly, fixture.viewModel.keyResolution.value)
            assertEquals(DeviceKey.Ready(FIRST_DEVICE_KEY), fixture.viewModel.deviceKey.value)
            assertEquals(FIRST_DEVICE_KEY, fixture.sshPublicKey())
        }

    @Test
    fun `a gpg key with an auth subkey selects it and makes no device key`() =
        runTest(testDispatcher) {
            val fixture = CloneRepoFixture(this, authSubkey = true)
            advanceUntilIdle()

            assertEquals(KeyResolution.GpgAvailable(GPG_AUTH_SUBKEY, SshKeySource.GPG_AUTH), fixture.viewModel.keyResolution.value)
            assertEquals(DeviceKey.None, fixture.viewModel.deviceKey.value)
            assertNull(fixture.sshPublicKey())
        }

    @Test
    fun `an empty repository path is rejected as required`() =
        runTest(testDispatcher) {
            val vm = CloneRepoFixture(this).viewModel

            vm.setRemoteUrl("")

            assertFalse(vm.validateRemoteUrl())
            assertEquals("repository path is required", vm.form.value.remoteUrlError)
        }

    @Test
    fun `a github repository path is valid`() =
        runTest(testDispatcher) {
            val vm = CloneRepoFixture(this).viewModel

            vm.setRemoteUrl("x/y.git")

            assertTrue(vm.validateRemoteUrl())
            assertNull(vm.form.value.remoteUrlError)
        }

    @Test
    fun `a pasted github ssh url keeps only the repository path`() =
        runTest(testDispatcher) {
            val vm = CloneRepoFixture(this).viewModel

            vm.setRemoteUrl("git@github.com:x/y.git")

            assertEquals("x/y.git", vm.form.value.remoteUrl)
        }

    @Test
    fun `an https url is rejected`() =
        runTest(testDispatcher) {
            val vm = CloneRepoFixture(this).viewModel

            vm.setRemoteUrl("https://github.com/x/y")

            assertFalse(vm.validateRemoteUrl())
            assertEquals("enter a github repo path like user/pass-store.git", vm.form.value.remoteUrlError)
        }

    @Test
    fun `selecting the device source makes and saves a device key`() =
        runTest(testDispatcher) {
            val fixture = CloneRepoFixture(this, authSubkey = true)

            fixture.viewModel.setSource(SshKeySource.DEVICE)
            advanceUntilIdle()

            assertEquals(KeyResolution.GpgAvailable(GPG_AUTH_SUBKEY, SshKeySource.DEVICE), fixture.viewModel.keyResolution.value)
            assertEquals(DeviceKey.Ready(FIRST_DEVICE_KEY), fixture.viewModel.deviceKey.value)
            assertEquals(FIRST_DEVICE_KEY, fixture.sshPublicKey())
        }

    @Test
    fun `selecting the device source again reuses the device key`() =
        runTest(testDispatcher) {
            val fixture = CloneRepoFixture(this, authSubkey = true)
            fixture.viewModel.setSource(SshKeySource.DEVICE)
            advanceUntilIdle()

            fixture.viewModel.setSource(SshKeySource.GPG_AUTH)
            fixture.viewModel.setSource(SshKeySource.DEVICE)
            advanceUntilIdle()

            assertEquals(DeviceKey.Ready(FIRST_DEVICE_KEY), fixture.viewModel.deviceKey.value)
            assertEquals(FIRST_DEVICE_KEY, fixture.sshPublicKey())
        }

    @Test
    fun `clone with the device key saves the device source and opens the clone`() =
        runTest(testDispatcher) {
            val fixture = CloneRepoFixture(this)
            fixture.viewModel.setRemoteUrl("x/y.git")

            fixture.viewModel.onClone()

            assertEquals("git@github.com:x/y.git", fixture.viewModel.navigation.first())
            assertEquals("device", fixture.sshKeySource())
            assertEquals(FIRST_DEVICE_KEY, fixture.sshPublicKey())
        }

    @Test
    fun `clone with the gpg auth subkey saves its ssh key and opens the clone`() =
        runTest(testDispatcher) {
            val fixture = CloneRepoFixture(this, authSubkey = true)
            fixture.viewModel.setRemoteUrl("x/y.git")

            fixture.viewModel.onClone(GPG_PASSPHRASE)

            assertEquals("git@github.com:x/y.git", fixture.viewModel.navigation.first())
            assertEquals(GPG_AUTH_SUBKEY.sshPublicKey, fixture.sshPublicKey())
            assertEquals("gpg_auth", fixture.sshKeySource())
            assertEquals(Extraction.Idle, fixture.viewModel.extraction.value)
        }

    @Test
    fun `clone with a wrong passphrase shows the failure and saves nothing`() =
        runTest(testDispatcher) {
            val fixture = CloneRepoFixture(this, authSubkey = true)
            fixture.viewModel.setRemoteUrl("x/y.git")

            fixture.viewModel.onClone("wrong")
            advanceUntilIdle()

            assertEquals(Extraction.Failed("wrong passphrase"), fixture.viewModel.extraction.value)
            assertNull(fixture.sshPublicKey())
            assertNull(fixture.sshKeySource())
        }

    @Test
    fun `regenerate replaces and saves the device key`() =
        runTest(testDispatcher) {
            val fixture = CloneRepoFixture(this)
            advanceUntilIdle()

            fixture.viewModel.regenerateSshKey()
            advanceUntilIdle()

            assertEquals(DeviceKey.Ready(SECOND_DEVICE_KEY), fixture.viewModel.deviceKey.value)
            assertEquals(SECOND_DEVICE_KEY, fixture.sshPublicKey())
        }

    @Test
    fun `regenerate while the gpg source is selected does not save the new device key`() =
        runTest(testDispatcher) {
            val fixture = CloneRepoFixture(this, authSubkey = true)
            fixture.viewModel.setSource(SshKeySource.DEVICE)
            fixture.viewModel.setSource(SshKeySource.GPG_AUTH)
            advanceUntilIdle()

            fixture.viewModel.regenerateSshKey()
            advanceUntilIdle()

            assertEquals(DeviceKey.Ready(SECOND_DEVICE_KEY), fixture.viewModel.deviceKey.value)
            assertEquals(FIRST_DEVICE_KEY, fixture.sshPublicKey())
        }
}
