// SPDX-License-Identifier: GPL-3.0-or-later
package com.zangetsu101.pass.browser.list

import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.zangetsu101.pass.gitsync.GitSync
import com.zangetsu101.pass.gitsync.SyncError
import com.zangetsu101.pass.gitsync.SyncStatus
import com.zangetsu101.pass.gitsync.TrackedBranch
import com.zangetsu101.pass.passstore.PassEntry
import com.zangetsu101.pass.passstore.PassStore
import com.zangetsu101.pass.preferences.AppPreferences
import dagger.assisted.Assisted
import dagger.assisted.AssistedFactory
import dagger.assisted.AssistedInject
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Named

internal data class EntryBrowserUiState(
    val entries: List<PassEntry> = emptyList(),
    val searchQuery: String = "",
    val treeView: Boolean = false,
    val collapsedDirs: Set<String> = emptySet(),
    val refreshing: Boolean = false,
    val selectedPath: String? = null,
    val conflictReview: ConflictReview? = null,
)

internal enum class ConflictReviewStep { LIST, CONFIRM, DISCARDING, FAILED }

internal data class ConflictReview(
    val reviewedStatus: SyncStatus,
    val conflict: SyncError.Conflict,
    val step: ConflictReviewStep = ConflictReviewStep.LIST,
) {
    val tracked: TrackedBranch get() = checkNotNull(reviewedStatus.tracked)
}

@HiltViewModel(assistedFactory = EntryBrowserViewModel.Factory::class)
internal class EntryBrowserViewModel
    @AssistedInject
    constructor(
        @Assisted initialQuery: String,
        private val passStore: PassStore,
        private val gitSync: GitSync,
        private val appPreferences: AppPreferences,
        @Named("IoDispatcher") private val ioDispatcher: CoroutineDispatcher,
    ) : ViewModel() {
        @AssistedFactory
        interface Factory {
            fun create(initialQuery: String): EntryBrowserViewModel
        }

        private val _state = MutableStateFlow(EntryBrowserUiState(searchQuery = initialQuery))
        val state: StateFlow<EntryBrowserUiState> = _state.asStateFlow()

        val syncState = gitSync.syncState

        val sshPublicKey: StateFlow<String?> =
            appPreferences.sshPublicKey.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

        init {
            viewModelScope.launch {
                try {
                    gitSync.syncStatus()
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: Exception) {
                    Log.w("EntryBrowser", "Could not load the sync status", failure)
                }
            }
            viewModelScope.launch {
                appPreferences.defaultViewTree.collect { tree ->
                    _state.update { it.copy(treeView = tree) }
                }
            }
            viewModelScope.launch {
                passStore.index.collect { entries ->
                    updateDisplayedEntries(entries, _state.value.searchQuery)
                }
            }
            viewModelScope.launch(ioDispatcher) {
                passStore.buildIndex()
            }
        }

        fun setSearchQuery(query: String) {
            _state.update { it.copy(searchQuery = query, selectedPath = null) }
            val entries = if (query.isEmpty()) passStore.index.value else passStore.search(query)
            updateDisplayedEntries(entries, query)
        }

        fun selectEntry(path: String) {
            _state.update {
                it.copy(selectedPath = path, collapsedDirs = it.collapsedDirs - path.substringBeforeLast('/', ""))
            }
        }

        fun toggleView() {
            _state.update { it.copy(treeView = !it.treeView, collapsedDirs = emptySet()) }
        }

        fun toggleDir(dir: String) {
            _state.update { state ->
                val collapsed =
                    if (dir in state.collapsedDirs) {
                        state.collapsedDirs - dir
                    } else {
                        state.collapsedDirs + dir
                    }
                state.copy(collapsedDirs = collapsed)
            }
        }

        fun sync() {
            if (_state.value.refreshing) return
            _state.update { it.copy(refreshing = true) }
            viewModelScope.launch {
                try {
                    gitSync.sync()
                } catch (_: SyncError) {
                }
                refreshIndex()
                _state.update { it.copy(refreshing = false) }
            }
        }

        private suspend fun refreshIndex() {
            try {
                passStore.buildIndex()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                Log.w("EntryBrowser", "Could not refresh the entries", failure)
            }
        }

        fun openReview() {
            val sync = syncState.value
            val conflict = sync.error as? SyncError.Conflict ?: return
            if (sync.status.tracked == null) return
            _state.update { it.copy(conflictReview = ConflictReview(sync.status, conflict)) }
        }

        fun closeReview() = updateReview { null }

        fun askToDiscard() = updateReview { it.copy(step = ConflictReviewStep.CONFIRM) }

        fun keepUnpushed() = updateReview { it.copy(step = ConflictReviewStep.LIST) }

        private fun updateReview(change: (ConflictReview) -> ConflictReview?) =
            _state.update { state ->
                val review = state.conflictReview
                if (review == null || review.step == ConflictReviewStep.DISCARDING) return@update state
                state.copy(conflictReview = change(review))
            }

        fun discardUnpushed() {
            val review = _state.value.conflictReview ?: return
            if (review.step != ConflictReviewStep.CONFIRM) return
            _state.update { it.copy(conflictReview = review.copy(step = ConflictReviewStep.DISCARDING)) }
            viewModelScope.launch {
                try {
                    gitSync.discardUnpushed(review.reviewedStatus)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    _state.update { it.copy(conflictReview = review.copy(step = ConflictReviewStep.FAILED)) }
                    return@launch
                }
                _state.update { it.copy(conflictReview = null) }
                refreshIndex()
            }
        }

        private fun updateDisplayedEntries(
            entries: List<PassEntry>,
            query: String,
        ) {
            val displayed = if (query.isEmpty()) entries else passStore.search(query)
            _state.update { it.copy(entries = displayed) }
        }
    }
