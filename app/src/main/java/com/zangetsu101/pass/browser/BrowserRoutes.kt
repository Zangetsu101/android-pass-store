// SPDX-License-Identifier: GPL-3.0-or-later
package com.zangetsu101.pass.browser

import android.widget.Toast
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.zangetsu101.pass.browser.create.CreateEntryPolicy
import com.zangetsu101.pass.browser.create.NewEntryScreen
import com.zangetsu101.pass.browser.create.NewEntryViewModel
import com.zangetsu101.pass.browser.detail.EntryDetailScreen
import com.zangetsu101.pass.browser.detail.EntryDetailViewModel
import com.zangetsu101.pass.browser.list.EntryBrowserScreen
import com.zangetsu101.pass.browser.list.EntryBrowserViewModel
import com.zangetsu101.pass.browser.list.EntryPickerScreen
import com.zangetsu101.pass.keymanagement.session.SessionOperations
import com.zangetsu101.pass.keymanagement.session.SessionState
import com.zangetsu101.pass.passstore.EntryPath
import com.zangetsu101.pass.passstore.PassEntry
import com.zangetsu101.pass.passstore.PassStore
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.io.IOException
import javax.inject.Inject
import com.zangetsu101.pass.passstore.SavedEntry as WrittenEntry

@Composable
fun EntryBrowserRoute(
    onOpenEntry: (PassEntry) -> Unit,
    onNewEntry: (initialPath: String) -> Unit,
    onOpenSettings: () -> Unit,
    onOpenSyncPanel: () -> Unit,
    addedPath: String? = null,
    onAddedPathHandled: () -> Unit = {},
) {
    EntryBrowserScreen(
        viewModel = entryBrowserViewModel(initialQuery = ""),
        updateViewModel = hiltViewModel(),
        onOpenEntry = onOpenEntry,
        onOpenSettings = onOpenSettings,
        onOpenSyncPanel = onOpenSyncPanel,
        onNewEntry = onNewEntry,
        addedPath = addedPath,
        onAddedPathHandled = onAddedPathHandled,
    )
}

/** The entry list that autofill opens to pick an entry. [initialQuery] applies once, so a rotation keeps the search of the user. */
@Composable
fun AutofillSearchRoute(
    initialQuery: String,
    onSelectEntry: (PassEntry) -> Unit,
) {
    EntryPickerScreen(viewModel = entryBrowserViewModel(initialQuery), onSelectEntry = onSelectEntry)
}

@Composable
private fun entryBrowserViewModel(initialQuery: String) =
    hiltViewModel<EntryBrowserViewModel, EntryBrowserViewModel.Factory>(
        creationCallback = { factory -> factory.create(initialQuery) },
    )

@Composable
fun EntryDetailRoute(
    entryPath: String,
    onBack: () -> Unit,
    onSessionRequired: () -> Unit,
) {
    val lookup: EntryDetailLookupViewModel = hiltViewModel()
    val context = LocalContext.current
    val sessionState by lookup.sessionState.collectAsState()
    val entry = remember(entryPath) { lookup.findEntry(entryPath) }
    if (entry == null) {
        LaunchedEffect(Unit) {
            Toast.makeText(context, "entry not found", Toast.LENGTH_SHORT).show()
            onBack()
        }
        return
    }
    val viewModel =
        hiltViewModel<EntryDetailViewModel, EntryDetailViewModel.Factory>(
            creationCallback = { factory -> factory.create(entry) },
        )
    EntryDetailScreen(
        viewModel = viewModel,
        onBack = onBack,
        sessionActive = sessionState is SessionState.Active,
        onSessionRequired = onSessionRequired,
    )
}

/**
 * Entry detail of an entry that another screen saved. While [showSaved] is true, the screen shows [saved] and does not decrypt again.
 * Each [viewModelKey] gets its own entry detail.
 */
@Composable
internal fun SavedEntryDetailRoute(
    entry: PassEntry,
    saved: WrittenEntry,
    showSaved: Boolean,
    viewModelKey: String,
    onBack: () -> Unit,
    onSessionRequired: () -> Unit,
) {
    val lookup: EntryDetailLookupViewModel = hiltViewModel()
    val sessionState by lookup.sessionState.collectAsState()
    val viewModel =
        hiltViewModel<EntryDetailViewModel, EntryDetailViewModel.Factory>(
            key = viewModelKey,
            creationCallback = { factory -> factory.create(entry) },
        )
    if (showSaved) remember(viewModel) { viewModel.showSavedEntry(saved) }
    EntryDetailScreen(
        viewModel = viewModel,
        onBack = onBack,
        sessionActive = sessionState is SessionState.Active,
        onSessionRequired = onSessionRequired,
    )
}

@Composable
fun NewEntryRoute(
    initialPath: String,
    onBack: () -> Unit,
    onOpenEntry: (filePath: String) -> Unit,
    onSaved: (path: String) -> Unit,
) {
    NewEntryScreen(
        viewModel = newEntryViewModel(initialPath, CreateEntryPolicy.Browser),
        onBack = onBack,
        onOpenEntry = onOpenEntry,
        onSaved = onSaved,
    )
}

/** The kind of entry that autofill asks to create. It decides which form the user sees. */
sealed interface AutofillEntryKind {
    data object Login : AutofillEntryKind

    data class Card(
        val requiresSecurityCode: Boolean = false,
    ) : AutofillEntryKind
}

/** The new-entry form for autofill. After the save, [onCreated] gets the saved entry, so autofill can fill the form with it. */
@Composable
fun AutofillCreateRoute(
    initialPath: String,
    kind: AutofillEntryKind,
    onCancel: () -> Unit,
    onCreated: (PassEntry) -> Unit,
) {
    val policy =
        when (kind) {
            AutofillEntryKind.Login -> CreateEntryPolicy.autofillLogin()
            is AutofillEntryKind.Card -> CreateEntryPolicy.autofillCard(kind.requiresSecurityCode)
        }
    val savedEntryVm: AutofillSavedEntryViewModel = hiltViewModel()
    val context = LocalContext.current
    val saved by savedEntryVm.savedEntry.collectAsState()
    LaunchedEffect(saved) {
        when (val result = saved) {
            is SavedEntry.Found -> {
                onCreated(result.entry)
            }

            SavedEntry.Missing -> {
                Toast.makeText(context, "entry saved, but couldn't fill the form", Toast.LENGTH_SHORT).show()
                onCancel()
            }

            null -> {
                Unit
            }
        }
    }
    NewEntryScreen(
        viewModel = newEntryViewModel(initialPath, policy),
        onBack = onCancel,
        onSaved = savedEntryVm::readSavedEntry,
    )
}

@Composable
private fun newEntryViewModel(
    initialPath: String,
    policy: CreateEntryPolicy,
) = hiltViewModel<NewEntryViewModel, NewEntryViewModel.Factory>(
    creationCallback = { factory -> factory.create(initialPath, policy) },
)

internal sealed interface SavedEntry {
    data class Found(
        val entry: PassEntry,
    ) : SavedEntry

    data object Missing : SavedEntry
}

@HiltViewModel
internal class EntryDetailLookupViewModel
    @Inject
    constructor(
        private val passStore: PassStore,
        sessionOperations: SessionOperations,
    ) : ViewModel() {
        val sessionState: StateFlow<SessionState> = sessionOperations.sessionState

        fun findEntry(path: String): PassEntry? = passStore.index.value.firstOrNull { it.path == path }
    }

@HiltViewModel
internal class AutofillSavedEntryViewModel
    @Inject
    constructor(
        private val passStore: PassStore,
    ) : ViewModel() {
        private val mutableSavedEntry = MutableStateFlow<SavedEntry?>(null)
        val savedEntry: StateFlow<SavedEntry?> = mutableSavedEntry.asStateFlow()

        fun readSavedEntry(path: String) {
            if (mutableSavedEntry.value != null) return
            viewModelScope.launch {
                val entry =
                    try {
                        passStore.readEntry(EntryPath(path).filePath)
                    } catch (_: IOException) {
                        null
                    }
                mutableSavedEntry.value = if (entry == null) SavedEntry.Missing else SavedEntry.Found(entry)
            }
        }
    }
