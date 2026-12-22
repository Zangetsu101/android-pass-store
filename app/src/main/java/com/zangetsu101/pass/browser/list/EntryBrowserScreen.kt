// SPDX-License-Identifier: GPL-3.0-or-later
package com.zangetsu101.pass.browser.list

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.FormatListBulleted
import androidx.compose.material.icons.filled.AccountTree
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.FloatingActionButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.dropShadow
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.shadow.Shadow
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.zangetsu101.pass.passstore.PassEntry
import com.zangetsu101.pass.ui.components.PassBanner
import com.zangetsu101.pass.ui.components.PassBannerRow
import com.zangetsu101.pass.ui.components.PassScaffold
import com.zangetsu101.pass.ui.components.PassSmallButton
import com.zangetsu101.pass.ui.components.PassTag
import com.zangetsu101.pass.ui.components.PassTextField
import com.zangetsu101.pass.ui.shareSshKey
import com.zangetsu101.pass.ui.theme.PassColorsDark
import com.zangetsu101.pass.ui.theme.PassShapes
import com.zangetsu101.pass.ui.theme.PassType
import com.zangetsu101.pass.update.UpdateBanner
import com.zangetsu101.pass.update.UpdateSheets
import com.zangetsu101.pass.update.UpdateViewModel
import com.zangetsu101.pass.update.tone
import kotlinx.coroutines.delay
import java.time.Duration
import java.time.Instant

@Composable
internal fun EntryBrowserScreen(
    viewModel: EntryBrowserViewModel,
    updateViewModel: UpdateViewModel,
    onOpenEntry: (PassEntry) -> Unit,
    onOpenSettings: () -> Unit,
    onNewEntry: (String) -> Unit,
    addedPath: String?,
    onAddedPathHandled: () -> Unit,
) {
    val state by viewModel.state.collectAsState()
    val sync by viewModel.syncState.collectAsState()
    val update by updateViewModel.state.collectAsState()
    var updateNotesOpen by remember { mutableStateOf(false) }
    val sshKey by viewModel.sshPublicKey.collectAsState()
    val context = LocalContext.current
    val now by produceState(Instant.now(), sync) {
        while (true) {
            val time = Instant.now()
            value = time
            val outcome = sync.recentOutcome(time)
            delay(if (outcome == null) 15_000 else Duration.between(time, outcome.time + OUTCOME_DURATION).toMillis() + 1)
        }
    }
    val chip = sync.chip(now, refreshing = state.refreshing)
    val chipColor = chip.tone.color()

    val syncRotation by if (chip.busy) {
        rememberInfiniteTransition(label = "sync").animateFloat(
            initialValue = 0f,
            targetValue = 360f,
            animationSpec = infiniteRepeatable(tween(1000, easing = LinearEasing)),
            label = "rotation",
        )
    } else {
        remember { mutableFloatStateOf(0f) }
    }

    val snackbar = remember { SnackbarHostState() }
    LaunchedEffect(addedPath) {
        if (addedPath != null) {
            viewModel.selectEntry("$addedPath.gpg")
            snackbar.showSnackbar("added $addedPath")
            onAddedPathHandled()
        }
    }

    PassScaffold(
        snackbarHost = { SnackbarHost(snackbar) },
        floatingActionButton = {
            if (!state.refreshing) {
                FloatingActionButton(
                    onClick = { onNewEntry(state.searchQuery) },
                    modifier =
                        Modifier
                            .size(44.dp)
                            .dropShadow(PassShapes.small, Shadow(radius = 20.dp, color = PassColorsDark.AccentMid))
                            .border(1.dp, PassColorsDark.Accent, PassShapes.small),
                    shape = PassShapes.small,
                    containerColor = PassColorsDark.AccentDim.compositeOver(PassColorsDark.Background),
                    elevation = FloatingActionButtonDefaults.elevation(0.dp, 0.dp, 0.dp, 0.dp),
                    contentColor = PassColorsDark.Accent,
                ) {
                    Icon(Icons.Default.Add, contentDescription = "add entry", modifier = Modifier.size(20.dp))
                }
            }
        },
    ) { padding ->
        Column(
            modifier =
                Modifier
                    .fillMaxSize()
                    .padding(padding),
        ) {
            BrowserTopBar {
                Row(
                    modifier =
                        Modifier
                            .weight(1f, fill = false)
                            .background(PassColorsDark.Surface, PassShapes.small)
                            .border(1.dp, PassColorsDark.Border2, PassShapes.small)
                            .clickable(enabled = !chip.busy, onClick = viewModel::sync)
                            .padding(horizontal = 9.dp, vertical = 5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                    Icon(
                        Icons.Default.Sync,
                        contentDescription = "sync",
                        tint = chipColor,
                        modifier = Modifier.size(11.dp).rotate(syncRotation),
                    )
                    Text(chip.label, style = PassType.Caption, color = chipColor, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                ViewToggleButton(state.treeView, viewModel::toggleView)
                IconButton(onClick = onOpenSettings) {
                    Box {
                        Icon(
                            Icons.Default.Settings,
                            contentDescription = "settings",
                            tint = PassColorsDark.TextDim,
                            modifier = Modifier.size(18.dp),
                        )
                        if (update.showSettingsDot) {
                            val tone = update.tone()
                            Box(
                                Modifier
                                    .align(Alignment.TopEnd)
                                    .size(6.dp)
                                    .dropShadow(CircleShape, Shadow(radius = 6.dp, color = tone.copy(alpha = 0.85f)))
                                    .background(tone, CircleShape),
                            )
                        }
                    }
                }
            }

            if (state.refreshing) {
                Row(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 4.dp)
                            .background(PassColorsDark.Surface, PassShapes.small)
                            .border(1.dp, PassColorsDark.AccentMid, PassShapes.small)
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Icon(
                        Icons.Default.Sync,
                        contentDescription = null,
                        tint = PassColorsDark.Accent,
                        modifier = Modifier.size(10.dp).rotate(syncRotation),
                    )
                    Text(
                        sync.command?.toString() ?: "syncing…",
                        style = PassType.Body,
                        color = PassColorsDark.Accent,
                    )
                }
            } else {
                sync.error?.problem()?.let { problem ->
                    SyncProblemBanner(
                        problem = problem,
                        sshKey = sshKey,
                        onShareKey = context::shareSshKey,
                        onRetry = viewModel::sync,
                        onReview = viewModel::openReview,
                        modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 2.dp),
                    )
                }
                if (update.showBanner) {
                    UpdateBanner(
                        state = update,
                        onNotes = { updateNotesOpen = true },
                        viewModel = updateViewModel,
                        modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 6.dp, bottom = 2.dp),
                    )
                }
                SearchField(state.searchQuery, viewModel::setSearchQuery)
            }

            HorizontalDivider(color = PassColorsDark.Border, thickness = 1.dp)
            EntryList(state, onToggleDir = viewModel::toggleDir, onEntryClick = onOpenEntry)
        }
    }

    state.conflictReview?.let { ConflictSheet(it, viewModel) }
    UpdateSheets(
        state = update,
        viewModel = updateViewModel,
        notesOpen = updateNotesOpen,
        onCloseNotes = { updateNotesOpen = false },
    )
}

@Composable
internal fun EntryPickerScreen(
    viewModel: EntryBrowserViewModel,
    onSelectEntry: (PassEntry) -> Unit,
) {
    val state by viewModel.state.collectAsState()
    PassScaffold { padding ->
        Column(
            modifier =
                Modifier
                    .fillMaxSize()
                    .padding(padding),
        ) {
            BrowserTopBar {
                ViewToggleButton(state.treeView, viewModel::toggleView)
            }
            SearchField(state.searchQuery, viewModel::setSearchQuery)
            HorizontalDivider(color = PassColorsDark.Border, thickness = 1.dp)
            EntryList(state, onToggleDir = viewModel::toggleDir, onEntryClick = onSelectEntry)
        }
    }
}

@Composable
private fun BrowserTopBar(actions: @Composable RowScope.() -> Unit) {
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .padding(start = 16.dp, end = 16.dp, top = 8.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column {
            Text("~/.password-store", style = PassType.Caption)
            Row {
                Text("pass", style = PassType.Title, color = PassColorsDark.Accent)
                Text(".android", style = PassType.Title.copy(color = PassColorsDark.TextDim, fontWeight = FontWeight.Light))
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically, content = actions)
    }
    HorizontalDivider(color = PassColorsDark.Border, thickness = 1.dp)
    Spacer(Modifier.height(8.dp))
}

@Composable
private fun ViewToggleButton(
    treeView: Boolean,
    onToggle: () -> Unit,
) {
    IconButton(onClick = onToggle) {
        Icon(
            if (treeView) Icons.AutoMirrored.Filled.FormatListBulleted else Icons.Default.AccountTree,
            contentDescription = if (treeView) "flat view" else "tree view",
            tint = PassColorsDark.TextDim,
            modifier = Modifier.size(18.dp),
        )
    }
}

@Composable
private fun SearchField(
    query: String,
    onQueryChange: (String) -> Unit,
) {
    PassTextField(
        value = query,
        onValueChange = onQueryChange,
        prefix = "> grep -r ",
        placeholder = "\"\"",
        modifier =
            Modifier
                .fillMaxWidth()
                .padding(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 12.dp),
    )
}

@Composable
private fun EntryList(
    state: EntryBrowserUiState,
    onToggleDir: (String) -> Unit,
    onEntryClick: (PassEntry) -> Unit,
) {
    Box(modifier = Modifier.alpha(if (state.refreshing) 0.45f else 1f)) {
        when {
            state.entries.isEmpty() && state.searchQuery.isNotEmpty() -> {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text("no results for '${state.searchQuery}'", style = PassType.Body)
                }
            }

            state.treeView -> {
                TreeView(
                    entries = state.entries,
                    selectedPath = state.selectedPath,
                    collapsedDirs = state.collapsedDirs,
                    onToggleDir = onToggleDir,
                    onEntryClick = onEntryClick,
                    enabled = !state.refreshing,
                )
            }

            else -> {
                FlatView(
                    entries = state.entries,
                    selectedPath = state.selectedPath,
                    onEntryClick = onEntryClick,
                    enabled = !state.refreshing,
                )
            }
        }
    }
}

private fun SyncTone.color(): Color =
    when (this) {
        SyncTone.ACCENT -> PassColorsDark.Accent
        SyncTone.DIM -> PassColorsDark.TextDim
        SyncTone.WARNING -> PassColorsDark.Warning
        SyncTone.DANGER -> PassColorsDark.Danger
    }

@Composable
private fun SyncProblemBanner(
    problem: SyncProblem,
    sshKey: String?,
    onShareKey: (String) -> Unit,
    onRetry: () -> Unit,
    onReview: () -> Unit,
    modifier: Modifier = Modifier,
) {
    PassBanner(borderColor = PassColorsDark.Danger, modifier = modifier) {
        PassBannerRow(problem.title, tone = PassColorsDark.Danger, sub = problem.reason, maxLines = 2) {
            for (action in problem.actions) {
                when (action) {
                    SyncProblemAction.SHARE_KEY -> {
                        if (sshKey != null) {
                            PassSmallButton("share key", PassColorsDark.TextDim, ghost = true) { onShareKey(sshKey) }
                        }
                    }

                    SyncProblemAction.RETRY -> {
                        PassSmallButton("retry", PassColorsDark.Accent, onClick = onRetry)
                    }

                    SyncProblemAction.REVIEW -> {
                        PassSmallButton("review", PassColorsDark.Danger, onClick = onReview)
                    }
                }
            }
        }
    }
}

@Composable
private fun FlatView(
    entries: List<PassEntry>,
    selectedPath: String?,
    onEntryClick: (PassEntry) -> Unit,
    enabled: Boolean = true,
) {
    val listState = rememberLazyListState()
    LaunchedEffect(entries, selectedPath) {
        val selectedIndex = entries.indexOfFirst { it.path == selectedPath }
        if (entries.isNotEmpty()) listState.scrollToItem(selectedIndex.coerceAtLeast(0))
    }
    LazyColumn(state = listState, contentPadding = PaddingValues(bottom = 64.dp)) {
        items(entries, key = { it.path }) { entry ->
            FlatEntryRow(
                entry = entry,
                selected = entry.path == selectedPath,
                enabled = enabled,
                onClick = { onEntryClick(entry) },
            )
            HorizontalDivider(color = PassColorsDark.Border, thickness = 1.dp)
        }
    }
}

@Composable
internal fun TreeView(
    entries: List<PassEntry>,
    selectedPath: String?,
    collapsedDirs: Set<String>,
    onToggleDir: (String) -> Unit,
    onEntryClick: (PassEntry) -> Unit,
    enabled: Boolean = true,
) {
    // A list, not a map: Map.equals ignores the order, so a search that only sorts the entries
    // would keep the old rows and the old scroll position.
    val grouped = remember(entries) { entries.groupBy { it.path.substringBeforeLast('/', "") }.toList() }
    val rows =
        remember(grouped, collapsedDirs) {
            buildList {
                for ((directory, directoryEntries) in grouped) {
                    val collapsed = directory.isNotEmpty() && directory in collapsedDirs
                    if (directory.isNotEmpty()) add(TreeRow.Directory(directory, directoryEntries.size, collapsed))
                    if (!collapsed) directoryEntries.forEach { add(TreeRow.Entry(it, indent = directory.isNotEmpty())) }
                }
            }
        }

    val listState = rememberLazyListState()
    val selectedIndex = if (selectedPath == null) -1 else rows.indexOfFirst { it is TreeRow.Entry && it.entry.path == selectedPath }
    val hasSelectedRow = selectedIndex >= 0
    LaunchedEffect(grouped, selectedPath, hasSelectedRow) {
        if (hasSelectedRow) {
            listState.scrollToItem(selectedIndex)
        } else if (selectedPath == null && rows.isNotEmpty()) {
            listState.scrollToItem(0)
        }
    }
    LazyColumn(state = listState, contentPadding = PaddingValues(bottom = 64.dp)) {
        items(rows, key = { it.key }) { row ->
            when (row) {
                is TreeRow.Directory -> {
                    DirHeader(
                        dir = row.path,
                        collapsed = row.collapsed,
                        count = row.count,
                        enabled = enabled,
                        onToggle = { onToggleDir(row.path) },
                    )
                }

                is TreeRow.Entry -> {
                    TreeEntryRow(
                        entry = row.entry,
                        indent = row.indent,
                        selected = row.entry.path == selectedPath,
                        enabled = enabled,
                        onClick = { onEntryClick(row.entry) },
                    )
                    HorizontalDivider(color = PassColorsDark.Border, thickness = 1.dp)
                }
            }
        }
    }
}

private sealed interface TreeRow {
    val key: String

    class Directory(
        val path: String,
        val count: Int,
        val collapsed: Boolean,
    ) : TreeRow {
        override val key = "directory:$path"
    }

    class Entry(
        val entry: PassEntry,
        val indent: Boolean,
    ) : TreeRow {
        override val key = "entry:${entry.path}"
    }
}

@Composable
private fun DirHeader(
    dir: String,
    collapsed: Boolean,
    count: Int,
    onToggle: () -> Unit,
    enabled: Boolean = true,
) {
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .clickable(enabled = enabled, onClick = onToggle)
                .padding(horizontal = 18.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            if (collapsed) "▶" else "▼",
            style = PassType.Caption.copy(color = PassColorsDark.AccentMid),
            modifier = Modifier.padding(end = 8.dp),
        )
        Text(text = "$dir/", style = PassType.Body.copy(color = PassColorsDark.Accent.copy(alpha = 0.75f)), modifier = Modifier.weight(1f))
        Text("$count", style = PassType.Caption.copy(color = PassColorsDark.TextFaint))
    }
}

@Composable
private fun TreeEntryRow(
    entry: PassEntry,
    indent: Boolean,
    selected: Boolean,
    onClick: () -> Unit,
    enabled: Boolean = true,
) {
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .entrySelection(selected)
                .clickable(enabled = enabled, onClick = onClick)
                .padding(start = if (indent) 40.dp else 18.dp, end = 18.dp, top = 12.dp, bottom = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(text = entry.username, style = PassType.Body, modifier = Modifier.weight(1f))
        if (entry.isCard) PassTag("card", Modifier.padding(end = 8.dp))
        Text("›", style = PassType.Caption.copy(color = PassColorsDark.TextFaint))
    }
}

@Composable
private fun FlatEntryRow(
    entry: PassEntry,
    selected: Boolean,
    onClick: () -> Unit,
    enabled: Boolean = true,
) {
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .entrySelection(selected)
                .clickable(enabled = enabled, onClick = onClick)
                .padding(horizontal = 18.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(entry.username, style = PassType.Body)
            entry.domain?.let {
                Text(it, style = PassType.Caption.copy(color = PassColorsDark.TextDim))
            }
        }
        if (entry.isCard) PassTag("card", Modifier.padding(end = 8.dp))
        Text("›", style = PassType.Caption.copy(color = PassColorsDark.TextFaint))
    }
}

private fun Modifier.entrySelection(isSelected: Boolean): Modifier =
    background(if (isSelected) PassColorsDark.AccentDim else Color.Transparent)
        .semantics { selected = isSelected }
