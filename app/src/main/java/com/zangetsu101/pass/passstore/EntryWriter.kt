// SPDX-License-Identifier: GPL-3.0-or-later
package com.zangetsu101.pass.passstore

import android.util.Log
import com.zangetsu101.pass.decryption.DecryptedEntry
import com.zangetsu101.pass.decryption.EntryEditSource
import com.zangetsu101.pass.decryption.RawEntry
import com.zangetsu101.pass.decryption.ciphertextDigest
import com.zangetsu101.pass.decryption.parseCredentials
import com.zangetsu101.pass.di.AppBackgroundScope
import com.zangetsu101.pass.gitsync.EncryptedEdit
import com.zangetsu101.pass.gitsync.FileCommitInfo
import com.zangetsu101.pass.gitsync.GitSync
import com.zangetsu101.pass.gitsync.RepositoryLocation
import com.zangetsu101.pass.gitsync.caseConflictMessage
import com.zangetsu101.pass.keymanagement.gpg.GpgKeyStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import javax.inject.Inject
import javax.inject.Named
import javax.inject.Singleton

@Singleton
class EntryWriter
    @Inject
    constructor(
        private val repository: RepositoryLocation,
        private val gitSync: GitSync,
        private val passStore: PassStore,
        private val keyStore: GpgKeyStore,
        @AppBackgroundScope private val scope: CoroutineScope,
        @Named("IoDispatcher") private val ioDispatcher: CoroutineDispatcher,
    ) {
        private val failures = Channel<Unit>(Channel.CONFLATED)
        val pushFailures = failures.receiveAsFlow()

        internal suspend fun save(
            entry: PassEntry,
            source: EntryEditSource,
            secret: String,
            notes: String,
            passwordSource: PasswordSource,
        ) = scope
            .async {
                val message = editCommitMessage(entry.path.removeSuffix(".gpg"), passwordSource)
                commitEdit(entry, source, message, source.entry.render(secret, notes), "entry changed on disk · reopen it to edit")
            }.await()

        internal suspend fun checkInsertPath(path: EntryPath): InsertPathCheck =
            withContext(ioDispatcher) {
                try {
                    val digest = existingDigest(repository.directory().canonicalFile, path)
                    if (digest == null) InsertPathCheck.Available else InsertPathCheck.Existing(digest)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: Exception) {
                    InsertPathCheck.Unavailable(if (failure is EntrySaveError) failure.message else "couldn't check the entry path")
                }
            }

        private fun existingDigest(
            root: File,
            path: EntryPath,
        ): ByteArray? {
            val file = File(root, path.filePath)
            if (file != file.canonicalFile || (file.exists() && !file.isFile)) {
                throw EntrySaveError("path is already in use")
            }
            root.caseConflictMessage(path.filePath)?.let { throw EntrySaveError(it) }
            EntryEncryption(keyStore.publicKeySource()).checkRecipients(root, path.filePath)
            return if (file.isFile) file.readBytes().ciphertextDigest() else null
        }

        internal suspend fun insert(
            path: EntryPath,
            expectedDigest: ByteArray?,
            secret: String,
            notes: String,
            passwordSource: PasswordSource,
        ) = scope
            .async {
                path.error?.let { throw EntrySaveError(it) }
                if (secret.isEmpty() || secret.any(Char::isWhitespace)) throw EntrySaveError("enter a password")
                commitInsert(
                    path,
                    expectedDigest,
                    insertCommitMessage(path.value, passwordSource),
                    "$secret\n$notes",
                    reportPushFailure = false,
                )
            }.await()

        internal suspend fun addOtp(
            entry: PassEntry,
            source: EntryEditSource,
            link: String,
        ) = scope
            .async {
                val message = otpAppendCommitMessage(entry.path.removeSuffix(".gpg"), replace = source.entry.hasOtp)
                commitEdit(entry, source, message, source.entry.withOtp(link), "entry changed on disk · decrypt it again")
            }.await()

        internal suspend fun insertOtp(
            path: EntryPath,
            link: String,
        ) = scope
            .async {
                path.error?.let { throw EntrySaveError(it) }
                commitInsert(path, expectedDigest = null, otpInsertCommitMessage(path.value), "$link\n", reportPushFailure = true)
            }.await()

        internal suspend fun delete(
            entry: PassEntry,
            expectedDigest: ByteArray,
        ) {
            scope
                .async {
                    val path = entry.path.removeSuffix(".gpg")
                    gitSync.commitDelete(entry.path, "Remove $path from store.") { original ->
                        if (!expectedDigest.contentEquals(original.ciphertextDigest())) {
                            throw EntrySaveError("entry changed on disk · reopen it to delete")
                        }
                        EntryEncryption(keyStore.publicKeySource()).author()
                    }
                    pushInBackground(reportFailure = false)
                    refreshIndex()
                }.await()
        }

        private suspend fun commitEdit(
            entry: PassEntry,
            source: EntryEditSource,
            message: String,
            plaintext: String,
            staleMessage: String,
        ): SavedEntry {
            lateinit var written: WrittenFile
            val commit =
                gitSync.commitEdit(entry.path, message) { root, original ->
                    if (!source.ciphertextDigest.contentEquals(original.ciphertextDigest())) throw EntrySaveError(staleMessage)
                    written = encryptFile(root, entry.path, plaintext)
                    written.edit
                }
            pushInBackground(reportFailure = true)
            scope.launch { refreshIndex() }
            return SavedEntry(DecryptedEntry(parseCredentials(plaintext, entry.username), written.rawEntry), commit)
        }

        private suspend fun commitInsert(
            path: EntryPath,
            expectedDigest: ByteArray?,
            message: String,
            plaintext: String,
            reportPushFailure: Boolean,
        ): SavedEntry {
            lateinit var written: WrittenFile
            val commit =
                gitSync.commitInsert(path.filePath, message) { root, original ->
                    if (!expectedDigest.contentEquals(original?.ciphertextDigest())) throw EntrySaveError(PATH_CHANGED_MESSAGE)
                    written = encryptFile(root, path.filePath, plaintext)
                    written.edit
                }
            pushInBackground(reportPushFailure)
            refreshIndex()
            return SavedEntry(DecryptedEntry(parseCredentials(plaintext, path.name), written.rawEntry), commit)
        }

        private fun encryptFile(
            root: File,
            filePath: String,
            plaintext: String,
        ): WrittenFile {
            val encryption = EntryEncryption(keyStore.publicKeySource())
            val ciphertext = encryption.encrypt(root, filePath, plaintext)
            return WrittenFile(EncryptedEdit(ciphertext, encryption.author()), RawEntry(plaintext, ciphertext.ciphertextDigest()))
        }

        private fun pushInBackground(reportFailure: Boolean) {
            scope.launch {
                try {
                    gitSync.push()
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    if (reportFailure) failures.trySend(Unit)
                }
            }
        }

        private suspend fun refreshIndex() {
            try {
                passStore.buildIndex()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                Log.w("EntryWriter", "Could not refresh the entry index", error)
            }
        }
    }

private class WrittenFile(
    val edit: EncryptedEdit,
    val rawEntry: RawEntry,
)

internal class SavedEntry(
    val entry: DecryptedEntry,
    val commit: FileCommitInfo,
)

internal const val PATH_CHANGED_MESSAGE = "entry changed on disk · check the path and try again"

/** Checks on disk if a new entry can use a path. */
internal fun interface InsertPathChecker {
    suspend fun checkInsertPath(path: EntryPath): InsertPathCheck
}

internal sealed interface InsertPathCheck {
    data object Available : InsertPathCheck

    class Existing(
        val digest: ByteArray,
    ) : InsertPathCheck

    class Unavailable(
        val message: String,
    ) : InsertPathCheck
}

internal class EntrySaveError(
    override val message: String,
) : Exception(message)
