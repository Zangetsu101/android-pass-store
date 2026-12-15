// SPDX-License-Identifier: GPL-3.0-or-later
package com.zangetsu101.pass.settings

import android.content.Intent
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.zangetsu101.pass.ui.components.PassBottomSheet
import com.zangetsu101.pass.ui.components.PassScaffold
import com.zangetsu101.pass.ui.components.SheetTitle
import com.zangetsu101.pass.ui.theme.PassColorsDark
import com.zangetsu101.pass.ui.theme.PassShapes
import com.zangetsu101.pass.ui.theme.PassType
import com.zangetsu101.pass.update.CheckStatus
import com.zangetsu101.pass.update.DownloadStatus
import com.zangetsu101.pass.update.UpdateCardContent
import com.zangetsu101.pass.update.UpdateChannel
import com.zangetsu101.pass.update.UpdateSheets
import com.zangetsu101.pass.update.UpdateState
import com.zangetsu101.pass.update.UpdateViewModel
import com.zangetsu101.pass.update.tone
import kotlinx.coroutines.launch
import java.time.ZoneId
import java.time.format.DateTimeFormatter

private val DATE_FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm").withZone(ZoneId.systemDefault())

private enum class ActiveSheet { UpdateChannel, DefaultView, ClipboardTimeout, SessionTimeout }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    viewModel: SettingsViewModel,
    updateViewModel: UpdateViewModel,
    onBack: () -> Unit,
    onClearedData: () -> Unit,
) {
    val state by viewModel.state.collectAsState()
    val sshKey by viewModel.sshPublicKey.collectAsState()
    val remoteUrl by viewModel.remoteUrl.collectAsState()
    val sessionTimeout by viewModel.sessionTimeoutMinutes.collectAsState()
    val clipboardTimeout by viewModel.clipboardTimeoutSeconds.collectAsState()
    val defaultViewTree by viewModel.defaultViewTree.collectAsState()
    val gpgKeyInfo by viewModel.gpgKeyInfo.collectAsState()
    val sessionActive by viewModel.sessionActive.collectAsState()
    val update by updateViewModel.state.collectAsState()
    var updateNotesOpen by remember { mutableStateOf(false) }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var showClearConfirm by remember { mutableStateOf(false) }
    var activeSheet by remember { mutableStateOf<ActiveSheet?>(null) }
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    fun closeSheet(action: () -> Unit = {}) {
        action()
        scope.launch { sheetState.hide() }.invokeOnCompletion { activeSheet = null }
    }

    PassScaffold(
        topBar = {
            SettingsTopBar(onBack = onBack, nightlyBuild = update.installed.isNightly)
        },
    ) { padding ->
        Column(
            modifier =
                Modifier
                    .fillMaxSize()
                    .padding(padding)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 18.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            // GIT
            SettingsSection(label = "git") {
                MetaRow("remote url", remoteUrl.ifEmpty { "not configured" })
                HorizontalDivider(color = PassColorsDark.Border, thickness = 1.dp)
                LastSyncRow(loaded = state.syncStatusLoaded, lastSyncTime = state.lastSyncTime)
                HorizontalDivider(color = PassColorsDark.Border, thickness = 1.dp)
                if (sshKey != null) {
                    TappableRow(
                        label = "ssh key",
                        value = sshKey!!.substringBefore(" "),
                        onClick = {
                            context.startActivity(
                                Intent.createChooser(
                                    Intent(Intent.ACTION_SEND).apply {
                                        type = "text/plain"
                                        putExtra(Intent.EXTRA_TEXT, sshKey)
                                    },
                                    "share ssh key",
                                ),
                            )
                        },
                    )
                } else {
                    MetaRow("ssh key", "none")
                }
            }

            // GPG
            SettingsSection(label = "gpg") {
                if (gpgKeyInfo != null) {
                    MetaRow("key id", gpgKeyInfo!!.first)
                    HorizontalDivider(color = PassColorsDark.Border, thickness = 1.dp)
                    MetaRow("uid", gpgKeyInfo!!.second)
                } else {
                    MetaRow("key", "not imported")
                }
            }

            // DISPLAY
            SettingsSection(label = "display") {
                TappableRow(
                    label = "default view",
                    value = if (defaultViewTree) "tree" else "flat",
                    onClick = { activeSheet = ActiveSheet.DefaultView },
                )
                HorizontalDivider(color = PassColorsDark.Border, thickness = 1.dp)
                TappableRow(
                    label = "clipboard timeout",
                    value = "${clipboardTimeout}s",
                    onClick = { activeSheet = ActiveSheet.ClipboardTimeout },
                )
            }

            // SESSION
            SettingsSection(label = "session") {
                TappableRow(
                    label = "session timeout",
                    value = sessionTimeoutLabel(sessionTimeout),
                    onClick = { activeSheet = ActiveSheet.SessionTimeout },
                )
                HorizontalDivider(color = PassColorsDark.Border, thickness = 1.dp)
                DangerRow(label = "clear session", enabled = sessionActive, onClick = { viewModel.clearSession() })
            }

            // AUTOFILL
            SettingsSection(label = "autofill") {
                DangerRow(
                    label = "clear autofill history",
                    onClick = {
                        viewModel.clearAutofillHistory { cleared ->
                            val message = if (cleared) "autofill history cleared" else "could not clear autofill history"
                            Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
                        }
                    },
                )
            }

            // STORE
            SettingsSection(label = "store") {
                DangerRow(
                    label = if (state.clearing) "clearing…" else "delete local store",
                    enabled = !state.clearing,
                    onClick = { showClearConfirm = true },
                )
            }

            // UPDATES
            UpdatesSection(
                state = update,
                viewModel = updateViewModel,
                onPickChannel = { activeSheet = ActiveSheet.UpdateChannel },
                onNotes = { updateNotesOpen = true },
            )

            val versionName =
                remember {
                    context.packageManager.getPackageInfo(context.packageName, 0).versionName ?: "?"
                }
            Text(
                "pass.android · v$versionName · linux pass compatible",
                style = PassType.Caption,
                modifier = Modifier.fillMaxWidth(),
                textAlign = androidx.compose.ui.text.style.TextAlign.Center,
            )
        }
    }

    if (activeSheet != null) {
        PassBottomSheet(onDismissRequest = { activeSheet = null }, sheetState = sheetState) {
            when (activeSheet) {
                ActiveSheet.UpdateChannel -> {
                    SheetTitle("update channel")
                    SheetOption(
                        label = "stable",
                        sub = "tagged v* releases",
                        selected = update.channel == UpdateChannel.STABLE,
                        onClick = { closeSheet { updateViewModel.setChannel(UpdateChannel.STABLE) } },
                    )
                    HorizontalDivider(color = PassColorsDark.Border, thickness = 1.dp)
                    SheetOption(
                        label = "nightly",
                        sub = "daily prereleases from main",
                        selected = update.channel == UpdateChannel.NIGHTLY,
                        onClick = { closeSheet { updateViewModel.setChannel(UpdateChannel.NIGHTLY) } },
                    )
                    Spacer(Modifier.height(20.dp))
                }

                ActiveSheet.DefaultView -> {
                    SheetTitle("default view")
                    SheetOption(
                        label = "tree",
                        sub = "hierarchical folder view",
                        selected = defaultViewTree,
                        onClick = { closeSheet { viewModel.setDefaultView(true) } },
                    )
                    HorizontalDivider(color = PassColorsDark.Border, thickness = 1.dp)
                    SheetOption(
                        label = "flat",
                        sub = "sorted by last accessed",
                        selected = !defaultViewTree,
                        onClick = { closeSheet { viewModel.setDefaultView(false) } },
                    )
                    Spacer(Modifier.height(20.dp))
                }

                ActiveSheet.ClipboardTimeout -> {
                    SheetTitle("clipboard timeout")
                    listOf(15, 30, 45, 60).forEachIndexed { index, seconds ->
                        if (index > 0) HorizontalDivider(color = PassColorsDark.Border, thickness = 1.dp)
                        TimeOption(
                            label = clipboardTimeoutLabel(seconds),
                            value = "${seconds}s",
                            selected = clipboardTimeout == seconds,
                            onClick = { closeSheet { viewModel.setClipboardTimeout(seconds) } },
                        )
                    }
                    Spacer(Modifier.height(20.dp))
                }

                ActiveSheet.SessionTimeout -> {
                    SheetTitle("session timeout")
                    listOf(5, 15, 30, 60, 0).forEachIndexed { index, minutes ->
                        if (index > 0) HorizontalDivider(color = PassColorsDark.Border, thickness = 1.dp)
                        TimeOption(
                            label = sessionTimeoutLabel(minutes),
                            value = if (minutes == 0) "∞" else "$minutes min",
                            selected = sessionTimeout == minutes,
                            onClick = { closeSheet { viewModel.setSessionTimeout(minutes) } },
                        )
                    }
                    Spacer(Modifier.height(20.dp))
                }

                null -> {}
            }
        }
    }

    UpdateSheets(
        state = update,
        viewModel = updateViewModel,
        notesOpen = updateNotesOpen,
        onCloseNotes = { updateNotesOpen = false },
    )

    if (showClearConfirm) {
        AlertDialog(
            onDismissRequest = { showClearConfirm = false },
            containerColor = PassColorsDark.Surface,
            titleContentColor = PassColorsDark.Danger,
            textContentColor = PassColorsDark.TextDim,
            title = { Text("delete local store?", style = PassType.Title.copy(color = PassColorsDark.Danger)) },
            text = {
                Text(
                    "this will delete all keys, the cloned repository, and all preferences. you will need to go through onboarding again.",
                    style = PassType.Body,
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    showClearConfirm = false
                    viewModel.clearAllData { result ->
                        result.message?.let { Toast.makeText(context, it, Toast.LENGTH_LONG).show() }
                        if (result.opensOnboarding) onClearedData()
                    }
                }) {
                    Text("delete", style = PassType.Body.copy(color = PassColorsDark.Danger))
                }
            },
            dismissButton = {
                TextButton(onClick = { showClearConfirm = false }) {
                    Text("cancel", style = PassType.Body.copy(color = PassColorsDark.TextDim))
                }
            },
        )
    }
}

private fun sessionTimeoutLabel(minutes: Int): String =
    when (minutes) {
        0 -> "unless cleared manually"
        5 -> "5 minutes"
        15 -> "15 minutes"
        30 -> "30 minutes"
        60 -> "1 hour"
        else -> "$minutes min"
    }

private fun clipboardTimeoutLabel(seconds: Int): String =
    when (seconds) {
        15 -> "15 seconds"
        30 -> "30 seconds"
        45 -> "45 seconds"
        60 -> "1 minute"
        else -> "${seconds}s"
    }

// ── Sub-composables ───────────────────────────────────────────────────────────

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SettingsTopBar(
    onBack: () -> Unit,
    nightlyBuild: Boolean,
) {
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .windowInsetsPadding(WindowInsets.statusBars)
                .padding(start = 18.dp, end = 18.dp, top = 12.dp, bottom = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        androidx.compose.material3.IconButton(onClick = onBack, modifier = Modifier.size(24.dp)) {
            Icon(
                Icons.AutoMirrored.Filled.KeyboardArrowLeft,
                contentDescription = "back",
                tint = PassColorsDark.TextDim,
                modifier = Modifier.size(14.dp),
            )
        }
        Spacer(Modifier.width(10.dp))
        Text("settings", style = PassType.Title, modifier = Modifier.weight(1f))
        if (nightlyBuild) {
            Text(
                "nightly",
                style = PassType.Caption.copy(color = PassColorsDark.Warning, fontWeight = FontWeight.Bold),
                modifier =
                    Modifier
                        .background(PassColorsDark.Warning.copy(alpha = 0.1f), PassShapes.extraSmall)
                        .border(1.dp, PassColorsDark.Warning.copy(alpha = 0.45f), PassShapes.extraSmall)
                        .padding(horizontal = 6.dp, vertical = 2.dp),
            )
        }
    }
}

@Composable
private fun UpdatesSection(
    state: UpdateState,
    viewModel: UpdateViewModel,
    onPickChannel: () -> Unit,
    onNotes: () -> Unit,
) {
    val showCard = state.available != null || state.download != DownloadStatus.Idle
    val border =
        when {
            showCard -> state.tone().copy(alpha = 0.45f)
            state.waitingForStable -> PassColorsDark.Warning.copy(alpha = 0.45f)
            else -> PassColorsDark.Border2
        }
    SettingsSection(label = "updates", borderColor = border) {
        TappableRow(
            label = "channel",
            value = state.channel.label,
            valueColor = if (state.channel == UpdateChannel.NIGHTLY) PassColorsDark.Warning else PassColorsDark.TextDim,
            onClick = onPickChannel,
        )
        HorizontalDivider(color = PassColorsDark.Border, thickness = 1.dp)
        if (showCard) {
            Box(
                Modifier
                    .fillMaxWidth()
                    .background(state.tone().copy(alpha = 0.05f))
                    .padding(horizontal = 14.dp, vertical = 10.dp),
            ) {
                UpdateCardContent(state, showDismiss = false, onNotes = onNotes, viewModel = viewModel)
            }
            return@SettingsSection
        }
        if (state.waitingForStable) {
            Text(
                "running a nightly build. the app returns to stable when the next stable release " +
                    "with a higher version code ships.",
                style = PassType.Caption.copy(color = PassColorsDark.Warning),
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .background(PassColorsDark.Warning.copy(alpha = 0.07f))
                        .padding(horizontal = 14.dp, vertical = 10.dp),
            )
            HorizontalDivider(color = PassColorsDark.Border, thickness = 1.dp)
        }
        val check = state.check
        TappableRow(
            label = "check for updates",
            value =
                when (check) {
                    CheckStatus.Idle -> ""
                    CheckStatus.Checking -> "checking…"
                    CheckStatus.UpToDate -> "up to date"
                    is CheckStatus.Failed -> "${check.message} · retry"
                },
            valueColor =
                when (check) {
                    CheckStatus.UpToDate -> PassColorsDark.Accent
                    is CheckStatus.Failed -> PassColorsDark.Danger
                    else -> PassColorsDark.TextDim
                },
            enabled = check != CheckStatus.Checking,
            onClick = viewModel::checkNow,
        )
    }
}

@Composable
private fun LastSyncRow(
    loaded: Boolean,
    lastSyncTime: java.time.Instant?,
) {
    MetaRow("last sync") {
        if (loaded) {
            MetaValue(lastSyncTime?.let { DATE_FMT.format(it) } ?: "never")
        } else {
            MetaPlaceholder()
        }
    }
}

@Composable
private fun MetaRow(
    key: String,
    value: String,
) {
    MetaRow(key) { MetaValue(value) }
}

@Composable
private fun MetaRow(
    key: String,
    value: @Composable () -> Unit,
) {
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(key, style = PassType.Body, modifier = Modifier.weight(1f))
        value()
    }
}

@Composable
private fun MetaValue(value: String) {
    Text(
        value,
        style = PassType.Caption.copy(color = PassColorsDark.TextDim),
        modifier = Modifier.padding(start = 12.dp),
        maxLines = 1,
    )
}

@Composable
private fun MetaPlaceholder() {
    // Reserve exactly the space a real date value would take, then draw a shimmer
    // bar over it. Sizing from a rendered sample string keeps the placeholder in
    // sync with the actual value's width/height without hardcoded dimensions.
    Box(modifier = Modifier.padding(start = 12.dp)) {
        Text(
            DATE_FMT.format(java.time.Instant.EPOCH),
            style = PassType.Caption.copy(color = Color.Transparent),
            maxLines = 1,
        )
        Box(
            modifier =
                Modifier
                    .matchParentSize()
                    .clip(PassShapes.extraSmall)
                    .background(PassColorsDark.Border2),
        )
    }
}

@Composable
private fun TappableRow(
    label: String,
    value: String,
    valueColor: Color = PassColorsDark.TextDim,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .clickable(enabled = enabled, onClick = onClick)
                .padding(horizontal = 14.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, style = PassType.Body, modifier = Modifier.weight(1f))
        Text(value, style = PassType.Caption.copy(color = valueColor), modifier = Modifier.padding(end = 6.dp))
        Icon(
            Icons.AutoMirrored.Filled.KeyboardArrowRight,
            contentDescription = null,
            tint = PassColorsDark.TextFaint,
            modifier = Modifier.size(10.dp),
        )
    }
}

@Composable
private fun SettingsSection(
    label: String,
    borderColor: Color = PassColorsDark.Border2,
    content: @Composable () -> Unit,
) {
    Column {
        Text(label, style = PassType.Label, modifier = Modifier.padding(bottom = 4.dp))
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .clip(PassShapes.small)
                    .background(PassColorsDark.Surface)
                    .border(1.dp, borderColor, PassShapes.small),
        ) { content() }
    }
}

@Composable
private fun DangerRow(
    label: String,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .then(if (enabled) Modifier.clickable(onClick = onClick) else Modifier)
                .padding(horizontal = 14.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            label,
            style = PassType.Body.copy(color = if (enabled) PassColorsDark.Danger else PassColorsDark.TextFaint),
            modifier = Modifier.weight(1f),
        )
        Icon(
            Icons.AutoMirrored.Filled.KeyboardArrowRight,
            contentDescription = null,
            tint = if (enabled) PassColorsDark.Danger.copy(alpha = 0.5f) else PassColorsDark.TextFaint,
            modifier = Modifier.size(10.dp),
        )
    }
}

@Composable
private fun SheetOption(
    label: String,
    sub: String? = null,
    selected: Boolean,
    onClick: () -> Unit,
) {
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .clickable(onClick = onClick)
                .background(if (selected) PassColorsDark.AccentDim else Color.Transparent)
                .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                label,
                style = PassType.Body.copy(color = if (selected) PassColorsDark.Accent else PassColorsDark.TextPrimary),
            )
            if (sub != null) {
                Text(sub, style = PassType.Caption, modifier = Modifier.padding(top = 2.dp))
            }
        }
        if (selected) {
            Icon(Icons.Filled.Check, contentDescription = null, tint = PassColorsDark.Accent, modifier = Modifier.size(12.dp))
        }
    }
}

@Composable
private fun TimeOption(
    label: String,
    value: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .clickable(onClick = onClick)
                .background(if (selected) PassColorsDark.AccentDim else Color.Transparent)
                .padding(horizontal = 16.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(
            label,
            style = PassType.Body.copy(color = if (selected) PassColorsDark.Accent else PassColorsDark.TextPrimary),
        )
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(value, style = PassType.Caption.copy(color = PassColorsDark.TextDim))
            if (selected) {
                Icon(Icons.Filled.Check, contentDescription = null, tint = PassColorsDark.Accent, modifier = Modifier.size(12.dp))
            }
        }
    }
}

// ── Previews: last sync row states ──────────────────────────────────────────────

@Composable
private fun LastSyncRowPreview(
    loaded: Boolean,
    lastSyncTime: java.time.Instant?,
) {
    Box(Modifier.background(PassColorsDark.Background).padding(18.dp)) {
        SettingsSection(label = "git") {
            LastSyncRow(loaded = loaded, lastSyncTime = lastSyncTime)
        }
    }
}

@Preview(name = "last sync · loading", showBackground = true, backgroundColor = 0xFF0B0D0B)
@Composable
private fun LastSyncRowLoadingPreview() {
    LastSyncRowPreview(loaded = false, lastSyncTime = null)
}

@Preview(name = "last sync · never", showBackground = true, backgroundColor = 0xFF0B0D0B)
@Composable
private fun LastSyncRowNeverPreview() {
    LastSyncRowPreview(loaded = true, lastSyncTime = null)
}

@Preview(name = "last sync · synced", showBackground = true, backgroundColor = 0xFF0B0D0B)
@Composable
private fun LastSyncRowSyncedPreview() {
    LastSyncRowPreview(loaded = true, lastSyncTime = java.time.Instant.parse("2026-07-04T09:41:00Z"))
}
