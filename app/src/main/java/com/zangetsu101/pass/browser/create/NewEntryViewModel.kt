// SPDX-License-Identifier: GPL-3.0-or-later
package com.zangetsu101.pass.browser.create

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.zangetsu101.pass.browser.platform.SecretClipboard
import com.zangetsu101.pass.generator.GeneratorSettings
import com.zangetsu101.pass.generator.PasswordDraft
import com.zangetsu101.pass.gitsync.SyncError
import com.zangetsu101.pass.passstore.EntryPath
import com.zangetsu101.pass.passstore.EntrySaveError
import com.zangetsu101.pass.passstore.EntryType
import com.zangetsu101.pass.passstore.EntryWriter
import com.zangetsu101.pass.passstore.InsertPathCheck
import com.zangetsu101.pass.passstore.InsertPathChecker
import com.zangetsu101.pass.passstore.PassEntry
import com.zangetsu101.pass.passstore.PassStore
import com.zangetsu101.pass.passstore.noteLineCount
import com.zangetsu101.pass.preferences.AppPreferences
import dagger.assisted.Assisted
import dagger.assisted.AssistedFactory
import dagger.assisted.AssistedInject
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.scan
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
        private val clipboard: SecretClipboard,
        private val writer: EntryWriter,
        private val pathChecker: InsertPathChecker,
        passStore: PassStore,
        private val preferences: AppPreferences,
        @Assisted policy: CreateEntryPolicy,
    ) : ViewModel() {
        @AssistedFactory
        interface Factory {
            fun create(
                initialPath: String,
                policy: CreateEntryPolicy,
            ): NewEntryViewModel
        }

        private val random = SecureRandom()

        /** The path is not a secret, so it goes into saved state and comes back after the process is killed (ADR 0002). */
        private val savedPathInput = savedState.getMutableStateFlow(PATH_INPUT_KEY, initialPath)

        /** A failed save can come from a change on disk, so each failure checks the path again. */
        private val recheckRequests = MutableStateFlow(0)

        // The draft holds secrets, so it starts again from the restored path (ADR 0002).
        private val mutableState =
            MutableStateFlow(
                NewEntryUiState(
                    pathInput = savedPathInput.value,
                    draft =
                        NewEntryDraft(initialPath, PasswordDraft.generate(random), policy = policy)
                            .updatePath(EntryPath(savedPathInput.value)),
                    liveStore = StoreView(entryPathOptions(passStore.index.value, passStore.folders.value)),
                ),
            )
        val state: StateFlow<NewEntryUiState> = mutableState.asStateFlow()

        init {
            combine(passStore.index, passStore.folders, ::entryPathOptions)
                .onEach { options -> mutableState.update { it.copy(liveStore = it.liveStore.copy(options = options)) } }
                .launchIn(viewModelScope)
            pathChecks(passStore)
                .onEach { check -> mutableState.update { it.copy(liveStore = it.liveStore.copy(pathCheck = check)) } }
                .launchIn(viewModelScope)
        }

        /**
         * The check on disk of the current path. A new path or a change of the store cancels the check that runs.
         * Until the new check ends, the state keeps the last result and marks it pending.
         */
        @OptIn(ExperimentalCoroutinesApi::class)
        private fun pathChecks(passStore: PassStore) =
            combine(savedPathInput, passStore.index, recheckRequests) { value, _, _ -> EntryPath(value) }
                .transformLatest<EntryPath, (PathCheck) -> PathCheck> { path ->
                    if (path.error != null) {
                        emit { PathCheck() }
                    } else {
                        emit { last -> last.copy(pending = true) }
                        val result = pathChecker.checkInsertPath(path)
                        emit { PathCheck(CheckedPath(path, result)) }
                    }
                }.scan(PathCheck()) { last, update -> update(last) }

        private fun editDraft(update: (NewEntryDraft) -> NewEntryDraft) {
            mutableState.update { it.copy(draft = update(it.draft), error = null) }
        }

        fun selectType(value: EntryType) = editDraft { it.selectType(value) }

        fun updatePath(value: String) {
            savedPathInput.value = value
            mutableState.update { it.copy(pathInput = value, draft = it.draft.updatePath(EntryPath(value)), error = null) }
        }

        fun updateCardNumber(value: String) = editDraft { it.updateCardNumber(value) }

        fun updatePassword(value: String) = editDraft { draft -> draft.updatePassword { it.type(value) } }

        fun regenerate() = editDraft { draft -> draft.updatePassword { it.regenerate(random) } }

        fun updateGenerator(settings: GeneratorSettings) = editDraft { draft -> draft.updatePassword { it.withSettings(settings, random) } }

        fun toggleNotes() = mutableState.update { it.copy(draft = it.draft.toggleNotes()) }

        fun toggleCopyAfterSave() = mutableState.update { it.copy(draft = it.draft.toggleCopyAfterSave()) }

        fun updateNotes(value: String) = editDraft { it.updateNotes(value) }

        fun copyPassword() {
            copySecret(mutableState.value.draft.passwordDraft.password)
        }

        private fun copySecret(value: String) {
            if (value.isEmpty()) return
            viewModelScope.launch {
                val timeout = preferences.clipboardTimeoutSeconds.first() * 1000L
                clipboard.copy("password", value, timeout)
            }
        }

        /** Saves to the current path. An existing entry waits for [replace]. Only a finished check of the current path can start a save. */
        fun save() {
            val current = mutableState.value
            val path = current.path
            when (val result = current.liveStore.pathCheck.resultFor(path)) {
                is InsertPathCheck.Existing -> mutableState.update { it.copy(replacement = EntryReplacement(path, result.digest)) }
                InsertPathCheck.Available -> insert(path, expectedDigest = null)
                is InsertPathCheck.Unavailable, null -> Unit
            }
        }

        fun replace() {
            val request = mutableState.value.replacement ?: return
            cancelReplace()
            insert(request.path, request.digest)
        }

        fun cancelReplace() {
            mutableState.update { it.copy(replacement = null) }
        }

        private fun insert(
            path: EntryPath,
            expectedDigest: ByteArray?,
        ) {
            val current = mutableState.value
            val draft = current.draft
            if (current.saving || current.savedPath != null || !draft.canSave(path, exists = expectedDigest != null)) return
            val plan = draft.plan(path, exists = expectedDigest != null)
            mutableState.update { it.copy(save = SaveState.Saving(it.liveStore), error = null) }
            viewModelScope.launch {
                try {
                    writer.insert(path, expectedDigest, plan.secret, draft.notes, plan.passwordSource)
                    if (draft.type == EntryType.Login && draft.copyAfterSave) copySecret(plan.secret)
                    mutableState.update { it.copy(draft = it.draft.cleared(), save = SaveState.Saved(current.liveStore, path.value)) }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: Exception) {
                    val message =
                        when (failure) {
                            is EntrySaveError, is SyncError.EditRejected -> failure.message
                            else -> "couldn't save entry"
                        }
                    mutableState.update { it.copy(error = message, save = SaveState.Idle) }
                    recheckRequests.update { it + 1 }
                }
            }
        }
    }

internal data class NewEntryUiState(
    val pathInput: String,
    val draft: NewEntryDraft,
    val liveStore: StoreView,
    val replacement: EntryReplacement? = null,
    private val save: SaveState = SaveState.Idle,
    val error: String? = null,
) {
    val path = EntryPath(pathInput)
    val saving = save is SaveState.Saving
    val savedPath = (save as? SaveState.Saved)?.path
    private val shownStore = save.store ?: liveStore
    val allowTypeSwitch get() = draft.policy.allowTypeSwitch

    val pathExists = shownStore.exists(path)

    val pathHint by lazy { shownStore.options.hint(path) }

    val suggestions by lazy { shownStore.options.suggestions(path).filter { it.folder || draft.policy.suggestExistingEntries } }

    val pathError = draft.shownPathError(path, pathExists) ?: shownStore.unavailableMessage

    val cardFolderWarning get() = draft.cardFolderWarning(path)

    val noteLineCount get() = noteLineCount(draft.notes)

    val savePlan get() = draft.plan(path, pathExists)

    val enabled = !saving && savedPath == null

    val canSave = enabled && shownStore.allowsSave && draft.canSave(path, pathExists)

    val changed get() = draft.changed(pathInput)

    val footerError get() = error ?: draft.notesError

    override fun toString() = "NewEntryUiState"
}

internal data class StoreView(
    val options: EntryPathOptions,
    val pathCheck: PathCheck = PathCheck(),
) {
    val unavailableMessage get() = (pathCheck.lastResult as? InsertPathCheck.Unavailable)?.message

    val allowsSave get() = pathCheck.lastResult == InsertPathCheck.Available || pathCheck.lastResult is InsertPathCheck.Existing

    fun exists(path: EntryPath) =
        when (pathCheck.resultFor(path)) {
            is InsertPathCheck.Existing -> true
            InsertPathCheck.Available -> false
            else -> path in options
        }
}

/** The save changes the store before the form closes, so [store] keeps the view from the start of the save. */
internal sealed interface SaveState {
    val store: StoreView?

    data object Idle : SaveState {
        override val store = null
    }

    class Saving(
        override val store: StoreView,
    ) : SaveState

    class Saved(
        override val store: StoreView,
        val path: String,
    ) : SaveState
}

/** The last check on disk of an entry path. While a newer check runs, it is [pending]. An invalid path gets no check. */
internal data class PathCheck(
    val checked: CheckedPath? = null,
    val pending: Boolean = false,
) {
    val lastResult get() = checked?.result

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
