// SPDX-License-Identifier: GPL-3.0-or-later
package com.zangetsu101.pass.browser

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.zangetsu101.pass.generator.GeneratorSettings
import com.zangetsu101.pass.generator.PasswordDraft
import com.zangetsu101.pass.gitsync.SyncError
import com.zangetsu101.pass.passstore.EntryPath
import com.zangetsu101.pass.passstore.EntrySaveError
import com.zangetsu101.pass.passstore.EntryWriter
import com.zangetsu101.pass.passstore.PassStore
import com.zangetsu101.pass.preferences.AppPreferences
import dagger.assisted.Assisted
import dagger.assisted.AssistedFactory
import dagger.assisted.AssistedInject
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.scan
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.transformLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.security.SecureRandom

@HiltViewModel(assistedFactory = NewEntryViewModel.Factory::class)
internal class NewEntryViewModel
    @AssistedInject
    constructor(
        @Assisted initialPath: String,
        savedState: SavedStateHandle,
        @ApplicationContext private val context: Context,
        private val writer: EntryWriter,
        private val pathChecker: EntryPathChecker,
        passStore: PassStore,
        private val preferences: AppPreferences,
        @Assisted origin: NewEntryOrigin,
    ) : ViewModel() {
        @AssistedFactory
        interface Factory {
            fun create(
                initialPath: String,
                origin: NewEntryOrigin,
            ): NewEntryViewModel
        }

        val entries = passStore.index
        val folders = passStore.folders
        private val random = SecureRandom()

        /** The path is not a secret, so it goes into saved state and comes back after the process is killed (ADR 0002). */
        private val savedPathInput = savedState.getMutableStateFlow(PATH_INPUT_KEY, initialPath)
        val pathInput: StateFlow<String> = savedPathInput.asStateFlow()

        /** A failed save can come from a change on disk, so each failure checks the path again. */
        private val recheckRequests = MutableStateFlow(0)

        /**
         * The check on disk of the current path. A new path or a change of the store cancels the check that runs.
         * Until the new check ends, the state keeps the last result and marks it pending.
         */
        @OptIn(ExperimentalCoroutinesApi::class)
        val pathCheck: StateFlow<PathCheck> =
            combine(savedPathInput, passStore.index, recheckRequests) { value, _, _ -> EntryPath(value) }
                .transformLatest<EntryPath, (PathCheck) -> PathCheck> { path ->
                    if (path.error != null) {
                        emit { PathCheck() }
                    } else {
                        emit { last -> last.copy(pending = true) }
                        val result = pathChecker.check(path)
                        emit { PathCheck(CheckedPath(path, result)) }
                    }
                }.scan(PathCheck()) { last, update -> update(last) }
                .stateIn(viewModelScope, SharingStarted.Eagerly, PathCheck())

        // The draft holds secrets, so it starts again from the restored path (ADR 0002).
        var draft by mutableStateOf(
            NewEntryDraft(initialPath, PasswordDraft.generate(random), origin = origin).updatePath(EntryPath(savedPathInput.value)),
        )
            private set

        var replacement by mutableStateOf<EntryReplacement?>(null)
            private set

        var saving by mutableStateOf(false)
            private set
        var error by mutableStateOf<String?>(null)
            private set
        var savedPath by mutableStateOf<String?>(null)
            private set

        fun selectType(value: EntryType) {
            draft = draft.selectType(value)
            error = null
        }

        fun updatePath(value: String) {
            savedPathInput.value = value
            draft = draft.updatePath(EntryPath(value))
            error = null
        }

        fun updateCardNumber(value: String) {
            draft = draft.updateCardNumber(value)
            error = null
        }

        fun updatePassword(value: String) {
            draft = draft.updatePassword { it.type(value) }
            error = null
        }

        fun regenerate() {
            draft = draft.updatePassword { it.regenerate(random) }
            error = null
        }

        fun updateGenerator(settings: GeneratorSettings) {
            draft = draft.updatePassword { it.withSettings(settings, random) }
            error = null
        }

        fun toggleNotes() {
            draft = draft.toggleNotes()
        }

        fun toggleCopyAfterSave() {
            draft = draft.toggleCopyAfterSave()
        }

        fun updateNotes(value: String) {
            draft = draft.updateNotes(value)
            error = null
        }

        fun copyPassword() {
            copySecret(draft.passwordDraft.password)
        }

        private fun copySecret(value: String) {
            if (value.isEmpty()) return
            viewModelScope.launch {
                val timeout = preferences.clipboardTimeoutSeconds.first() * 1000L
                copySecretToClipboard(context, "password", value, timeout)
            }
        }

        /** Saves to the current path. An existing entry waits for [replace]. Only a finished check of the current path can start a save. */
        fun save() {
            val path = EntryPath(savedPathInput.value)
            when (val result = pathCheck.value.resultFor(path)) {
                is InsertPathCheck.Existing -> replacement = EntryReplacement(path, result.digest)
                InsertPathCheck.Available -> insert(path, expectedDigest = null)
                is InsertPathCheck.Unavailable, null -> Unit
            }
        }

        fun replace() {
            val request = replacement ?: return
            replacement = null
            insert(request.path, request.digest)
        }

        fun cancelReplace() {
            replacement = null
        }

        private fun insert(
            path: EntryPath,
            expectedDigest: ByteArray?,
        ) {
            val current = draft
            if (saving || savedPath != null || !current.canSave(path, exists = expectedDigest != null)) return
            val plan = current.plan(path, exists = expectedDigest != null)
            saving = true
            error = null
            viewModelScope.launch {
                try {
                    writer.insert(path, expectedDigest, plan.secret, current.notes, plan.passwordSource)
                    if (current.type == EntryType.Login && current.copyAfterSave) copySecret(plan.secret)
                    draft = draft.cleared()
                    savedPath = path.value
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: Exception) {
                    error =
                        when (failure) {
                            is EntrySaveError, is SyncError.EditRejected -> failure.message
                            else -> "couldn't save entry"
                        }
                    recheckRequests.update { it + 1 }
                } finally {
                    saving = false
                }
            }
        }
    }

/** The last check on disk of an entry path. While a newer check runs, it is [pending]. An invalid path gets no check. */
internal data class PathCheck(
    val checked: CheckedPath? = null,
    val pending: Boolean = false,
) {
    val result get() = checked?.result

    /** The result that can start a save: a finished check of [current]. */
    fun resultFor(current: EntryPath) = checked?.takeIf { !pending && it.path.value == current.value }?.result
}

internal class CheckedPath(
    val path: EntryPath,
    val result: InsertPathCheck,
)

internal class EntryReplacement(
    val path: EntryPath,
    val digest: ByteArray,
)

private const val PATH_INPUT_KEY = "path_input"
