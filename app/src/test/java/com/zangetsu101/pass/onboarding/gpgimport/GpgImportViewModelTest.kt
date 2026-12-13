// SPDX-License-Identifier: GPL-3.0-or-later
package com.zangetsu101.pass.onboarding.gpgimport

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.emptyPreferences
import com.zangetsu101.pass.keymanagement.crypto.PlainCryptoStore
import com.zangetsu101.pass.keymanagement.gpg.GpgImportCandidate
import com.zangetsu101.pass.keymanagement.gpg.GpgImportReaderImpl
import com.zangetsu101.pass.keymanagement.gpg.GpgKeyInspector
import com.zangetsu101.pass.keymanagement.gpg.GpgKeyStoreImpl
import com.zangetsu101.pass.keymanagement.gpg.importvalidation.EncryptionSubkeyValidation
import com.zangetsu101.pass.keymanagement.gpg.importvalidation.GpgImportValidationId
import com.zangetsu101.pass.keymanagement.gpg.importvalidation.PassphraseProtectionValidation
import com.zangetsu101.pass.keymanagement.gpg.importvalidation.PrivateKeyMaterialValidation
import com.zangetsu101.pass.keymanagement.gpg.importvalidation.ReusableGitSshSubkeyValidation
import com.zangetsu101.pass.keymanagement.gpg.importvalidation.SubkeyValidityValidation
import com.zangetsu101.pass.onboarding.gpgimport.StepStatus.FAILED
import com.zangetsu101.pass.onboarding.gpgimport.StepStatus.NEUTRAL
import com.zangetsu101.pass.onboarding.gpgimport.StepStatus.NOT_CHECKED
import com.zangetsu101.pass.onboarding.gpgimport.StepStatus.PASSED
import com.zangetsu101.pass.preferences.AppPreferences
import com.zangetsu101.pass.testing.EncryptionSubkey
import com.zangetsu101.pass.testing.GPG_KEY_CREATED
import com.zangetsu101.pass.testing.InMemoryCryptoStore
import com.zangetsu101.pass.testing.armoredKey
import com.zangetsu101.pass.testing.testAppPreferences
import com.zangetsu101.pass.validation.Validation
import com.zangetsu101.pass.validation.ValidationDescriptor
import com.zangetsu101.pass.validation.ValidationResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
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
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.MethodSource
import java.io.File
import java.io.IOException

@OptIn(ExperimentalCoroutinesApi::class)
class GpgImportViewModelTest {
    private val testDispatcher = StandardTestDispatcher()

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

    private inner class ImportFixture(
        scope: TestScope,
        cryptoStore: PlainCryptoStore = InMemoryCryptoStore(),
        encryptionSubkeyValidation: Validation<GpgImportCandidate, GpgImportValidationId> =
            EncryptionSubkeyValidation(GpgKeyInspector()),
        val preferences: AppPreferences = scope.testAppPreferences(tempDir),
    ) {
        val keyStore = GpgKeyStoreImpl(cryptoStore)
        val viewModel =
            GpgImportViewModel(
                keyStore,
                GpgImportReaderImpl(),
                setOf(
                    encryptionSubkeyValidation,
                    SubkeyValidityValidation(GpgKeyInspector()),
                    PrivateKeyMaterialValidation(GpgKeyInspector()),
                    PassphraseProtectionValidation(),
                    ReusableGitSshSubkeyValidation(GpgKeyInspector()),
                ),
                preferences,
                testDispatcher,
            )
        val state get() = viewModel.state.value

        fun start(armoredKey: String) {
            viewModel.setGpgKeyText(armoredKey)
            viewModel.importGpgKey()
        }

        suspend fun gpgImported() = preferences.gpgImported.first()
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("rejections")
    fun `a rejected key fails its checklist group and is not stored`(
        case: String,
        armoredKey: String,
        statuses: List<StepStatus>,
        title: String,
    ) = runTest(testDispatcher) {
        val import = ImportFixture(this)

        import.start(armoredKey)
        advanceUntilIdle()

        assertEquals(ModalPhase.FAILED, import.state.importModal?.phase)
        assertEquals(statuses, import.state.importModal?.statuses())
        assertEquals(title, import.state.gpgImportError?.title)
        assertFalse(import.state.gpgImported)
        assertFalse(import.keyStore.exists())
        assertFalse(import.gpgImported())
    }

    @Test
    fun `an expired encryption subkey names the subkey in the error`() =
        runTest(testDispatcher) {
            val import = ImportFixture(this)

            import.start(armoredKey(encryptionSubkey = EncryptionSubkey.EXPIRED))
            advanceUntilIdle()

            assertEquals(
                ImportError(
                    "encryption key expired",
                    "your encryption key (F6AD8F02) is expired or revoked. renew it in gpg, then re-export with --export-secret-subkeys.",
                ),
                import.state.gpgImportError,
            )
        }

    @Test
    fun `a binary key that is not a secret key shows the malformed key failure`() =
        runTest(testDispatcher) {
            val import = ImportFixture(this)

            import.viewModel.setGpgKeyFromBytes(byteArrayOf(0))
            advanceUntilIdle()

            assertEquals(ModalPhase.FAILED, import.state.importModal?.phase)
            assertEquals(listOf(FAILED, NOT_CHECKED, NOT_CHECKED, NOT_CHECKED, NOT_CHECKED), import.state.importModal?.statuses())
            assertEquals("unrecognized key", import.state.gpgImportError?.title)
        }

    @Test
    fun `a valid key passes the checklist and is stored and marked imported`() =
        runTest(testDispatcher) {
            val import = ImportFixture(this)
            val armored = armoredKey()

            import.start(armored)
            advanceUntilIdle()

            assertEquals(ModalPhase.SUCCESS, import.state.importModal?.phase)
            assertEquals(listOf(PASSED, PASSED, PASSED, NEUTRAL, PASSED), import.state.importModal?.statuses())
            assertNull(import.state.gpgImportError)
            assertTrue(import.state.gpgImported)
            assertEquals(armored, String(import.keyStore.get(), Charsets.UTF_8))
            assertTrue(import.gpgImported())
        }

    @Test
    fun `a key with an ed25519 auth subkey passes the github ssh key group`() =
        runTest(testDispatcher) {
            val import = ImportFixture(this)

            import.start(armoredKey(authSubkeyDates = listOf(GPG_KEY_CREATED)))
            advanceUntilIdle()

            assertEquals(listOf(PASSED, PASSED, PASSED, PASSED, PASSED), import.state.importModal?.statuses())
        }

    @Test
    fun `a validation that throws fails its checklist group`() =
        runTest(testDispatcher) {
            val import = ImportFixture(this, encryptionSubkeyValidation = ThrowingEncryptionSubkeyValidation)

            import.start(armoredKey())
            advanceUntilIdle()

            assertEquals(ModalPhase.FAILED, import.state.importModal?.phase)
            assertEquals(listOf(PASSED, FAILED, NOT_CHECKED, NOT_CHECKED, NOT_CHECKED), import.state.importModal?.statuses())
            assertEquals("validation failed", import.state.gpgImportError?.title)
            assertFalse(import.keyStore.exists())
        }

    @Test
    fun `a key store failure fails the store group and marks nothing imported`() =
        runTest(testDispatcher) {
            val import = ImportFixture(this, cryptoStore = FailingCryptoStore())

            import.start(armoredKey())
            advanceUntilIdle()

            assertEquals(ModalPhase.FAILED, import.state.importModal?.phase)
            assertEquals(listOf(PASSED, PASSED, PASSED, NEUTRAL, FAILED), import.state.importModal?.statuses())
            assertEquals("could not save key", import.state.gpgImportError?.title)
            assertFalse(import.state.gpgImported)
            assertFalse(import.gpgImported())
        }

    @Test
    fun `a preferences failure fails the store group and deletes the stored key`() =
        runTest(testDispatcher) {
            val import = ImportFixture(this, preferences = AppPreferences(ReadOnlyDataStore))

            import.start(armoredKey())
            advanceUntilIdle()

            assertEquals(ModalPhase.FAILED, import.state.importModal?.phase)
            assertEquals(listOf(PASSED, PASSED, PASSED, NEUTRAL, FAILED), import.state.importModal?.statuses())
            assertEquals("could not save key", import.state.gpgImportError?.title)
            assertFalse(import.state.gpgImported)
            assertFalse(import.keyStore.exists())
        }

    @Test
    fun `cancel during a check closes the modal and the import does not continue`() =
        runTest(testDispatcher) {
            val import = ImportFixture(this)
            import.start(armoredKey())
            import.viewModel.state.first { it.importModal?.statuses()?.get(1) == StepStatus.RUNNING }

            import.viewModel.cancelImport()
            advanceUntilIdle()

            assertNull(import.state.importModal)
            assertFalse(import.state.gpgImported)
            assertFalse(import.keyStore.exists())
            assertFalse(import.gpgImported())
        }

    @Test
    fun `new key text clears the error and the modal of a failed import`() =
        runTest(testDispatcher) {
            val import = ImportFixture(this)
            import.start("not a pgp key at all")
            advanceUntilIdle()

            import.viewModel.setGpgKeyText("foo")

            assertEquals(GpgImportUiState(gpgKeyText = "foo"), import.state)
        }

    @Test
    fun `new key text clears the imported flag and the modal of a successful import`() =
        runTest(testDispatcher) {
            val import = ImportFixture(this)
            import.start(armoredKey())
            advanceUntilIdle()
            assertTrue(import.state.gpgImported)

            import.viewModel.setGpgKeyText("foo")

            assertEquals(GpgImportUiState(gpgKeyText = "foo"), import.state)
        }

    @Test
    fun `choose another key clears the modal and the input`() =
        runTest(testDispatcher) {
            val import = ImportFixture(this)
            import.start(armoredKey())

            import.viewModel.chooseAnotherKey()

            assertEquals("", import.state.gpgKeyText)
            assertNull(import.state.importModal)
        }

    private fun ImportModalState.statuses(): List<StepStatus> = groups.map { it.status }

    private object ThrowingEncryptionSubkeyValidation : Validation<GpgImportCandidate, GpgImportValidationId> {
        override val descriptor = ValidationDescriptor(GpgImportValidationId.ENCRYPTION_SUBKEY, required = true)

        override fun validate(candidate: GpgImportCandidate): ValidationResult = throw IllegalStateException("boom")
    }

    /** A Keystore that cannot save. */
    private class FailingCryptoStore : PlainCryptoStore by InMemoryCryptoStore() {
        override fun store(data: ByteArray) = throw IOException("keystore unavailable")
    }

    /** A preferences file that can be read but not written. */
    private object ReadOnlyDataStore : DataStore<Preferences> {
        override val data = flowOf(emptyPreferences())

        override suspend fun updateData(transform: suspend (Preferences) -> Preferences): Preferences = throw IOException("disk full")
    }

    companion object {
        @JvmStatic
        fun rejections(): List<Arguments> =
            listOf(
                Arguments.of(
                    "malformed text",
                    "not a pgp key at all",
                    listOf(FAILED, NOT_CHECKED, NOT_CHECKED, NOT_CHECKED, NOT_CHECKED),
                    "unrecognized key",
                ),
                Arguments.of(
                    "no encryption subkey",
                    armoredKey(encryptionSubkey = EncryptionSubkey.NONE),
                    listOf(PASSED, FAILED, NOT_CHECKED, NOT_CHECKED, NOT_CHECKED),
                    "no encryption key",
                ),
                Arguments.of(
                    "expired encryption subkey",
                    armoredKey(encryptionSubkey = EncryptionSubkey.EXPIRED),
                    listOf(PASSED, FAILED, NOT_CHECKED, NOT_CHECKED, NOT_CHECKED),
                    "encryption key expired",
                ),
                Arguments.of(
                    "encryption subkey without private key",
                    armoredKey(encryptionSubkey = EncryptionSubkey.STUB),
                    listOf(PASSED, FAILED, NOT_CHECKED, NOT_CHECKED, NOT_CHECKED),
                    "private key missing",
                ),
                Arguments.of(
                    "no passphrase",
                    armoredKey(passphrase = null),
                    listOf(PASSED, PASSED, FAILED, NOT_CHECKED, NOT_CHECKED),
                    "key not protected",
                ),
                Arguments.of(
                    "expired encryption subkey and no passphrase",
                    armoredKey(passphrase = null, encryptionSubkey = EncryptionSubkey.EXPIRED),
                    listOf(PASSED, FAILED, NOT_CHECKED, NOT_CHECKED, NOT_CHECKED),
                    "encryption key expired",
                ),
                Arguments.of(
                    "no encryption subkey and no passphrase",
                    armoredKey(passphrase = null, encryptionSubkey = EncryptionSubkey.NONE),
                    listOf(PASSED, FAILED, NOT_CHECKED, NOT_CHECKED, NOT_CHECKED),
                    "no encryption key",
                ),
            )
    }
}
