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
                commitInsert(path, expectedDigest, insertCommitMessage(path.value, passwordSource), "$secret\n$notes")
                pushInBackground(reportFailure = false)
                refreshIndex()
            }.await()

        /** Adds [uri] to [entry] as `pass otp append` does. It replaces the OTP Line that the entry has. */
        internal suspend fun addOtp(
            entry: PassEntry,
            source: EntryEditSource,
            uri: String,
        ) = scope
            .async {
                val message = otpAppendCommitMessage(entry.path.removeSuffix(".gpg"), replace = source.entry.hasOtp)
                commitEdit(entry, source, message, source.entry.withOtp(uri), "entry changed on disk · decrypt it again")
            }.await()

        /** Makes an OTP-only Entry at [path] as `pass otp insert` does. The path must be free. */
        internal suspend fun insertOtp(
            path: EntryPath,
            uri: String,
        ) = scope
            .async {
                path.error?.let { throw EntrySaveError(it) }
                val plaintext = "$uri\n"
                val (commit, rawEntry) = commitInsert(path, expectedDigest = null, otpInsertCommitMessage(path.value), plaintext)
                pushInBackground(reportFailure = true)
                refreshIndex()
                SavedEntry(DecryptedEntry(parseCredentials(plaintext, path.name), rawEntry), commit)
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

        /** Commits [plaintext] over [entry] when the file still has the digest of [source]. */
        private suspend fun commitEdit(
            entry: PassEntry,
            source: EntryEditSource,
            message: String,
            plaintext: String,
            staleMessage: String,
        ): SavedEntry {
            lateinit var rawEntry: RawEntry
            val commit =
                gitSync.commitEdit(entry.path, message) { root, original ->
                    if (!source.ciphertextDigest.contentEquals(original.ciphertextDigest())) throw EntrySaveError(staleMessage)
                    val encryption = EntryEncryption(keyStore.publicKeySource())
                    val ciphertext = encryption.encrypt(root, entry.path, plaintext)
                    rawEntry = RawEntry(plaintext, ciphertext.ciphertextDigest())
                    EncryptedEdit(ciphertext, encryption.author())
                }
            pushInBackground(reportFailure = true)
            scope.launch { refreshIndex() }
            return SavedEntry(DecryptedEntry(parseCredentials(plaintext, entry.username), rawEntry), commit)
        }

        /**
         * Commits [plaintext] at [path] when the file there still has [expectedDigest], or is missing when it is null.
         * It returns the commit and the entry as it was written.
         */
        private suspend fun commitInsert(
            path: EntryPath,
            expectedDigest: ByteArray?,
            message: String,
            plaintext: String,
        ): Pair<FileCommitInfo, RawEntry?> {
            var rawEntry: RawEntry? = null
            val commit =
                gitSync.commitInsert(path.filePath, message) { root, original ->
                    if (!expectedDigest.contentEquals(original?.ciphertextDigest())) throw EntrySaveError(PATH_CHANGED_MESSAGE)
                    val encryption = EntryEncryption(keyStore.publicKeySource())
                    val ciphertext = encryption.encrypt(root, path.filePath, plaintext)
                    rawEntry = RawEntry(plaintext, ciphertext.ciphertextDigest())
                    EncryptedEdit(ciphertext, encryption.author())
                }
            return commit to rawEntry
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

internal class SavedEntry(
    val entry: DecryptedEntry,
    val commit: FileCommitInfo,
)

/** The save error when a file appeared at the path after the check of the path. */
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
