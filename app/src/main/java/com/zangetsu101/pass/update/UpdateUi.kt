// SPDX-License-Identifier: GPL-3.0-or-later
package com.zangetsu101.pass.update

import android.content.ActivityNotFoundException
import android.content.Intent
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import com.zangetsu101.pass.ui.components.PassBanner
import com.zangetsu101.pass.ui.components.PassBannerRow
import com.zangetsu101.pass.ui.components.PassBottomSheet
import com.zangetsu101.pass.ui.components.PassSmallButton
import com.zangetsu101.pass.ui.theme.PassColorsDark
import com.zangetsu101.pass.ui.theme.PassShapes
import com.zangetsu101.pass.ui.theme.PassType
import java.util.Locale

/** Warning for a nightly release, danger for a failed download, accent for a stable release. */
fun UpdateState.tone(): Color =
    when {
        download is DownloadStatus.Failed -> PassColorsDark.Danger
        available?.release?.prerelease == true -> PassColorsDark.Warning
        else -> PassColorsDark.Accent
    }

/** The bordered update banner above the search field of the entry browser. */
@Composable
fun UpdateBanner(
    state: UpdateState,
    onNotes: () -> Unit,
    viewModel: UpdateViewModel,
    modifier: Modifier = Modifier,
) {
    val tone = state.tone()
    PassBanner(borderColor = if (state.download is DownloadStatus.Failed) tone else tone.copy(alpha = 0.45f), modifier = modifier) {
        UpdateCardContent(state, showDismiss = true, onNotes = onNotes, viewModel = viewModel)
    }
}

/**
 * The content of an update card: the release and its actions, or the progress of the
 * download. [showDismiss] adds the `✕` that hides the banner for this release.
 */
@Composable
fun UpdateCardContent(
    state: UpdateState,
    showDismiss: Boolean,
    onNotes: () -> Unit,
    viewModel: UpdateViewModel,
) {
    UpdateCardContent(
        state = state,
        showDismiss = showDismiss,
        onNotes = onNotes,
        onUpdate = viewModel::startUpdate,
        onDismiss = viewModel::dismissBanner,
        onCancel = viewModel::cancelDownload,
        onCloseError = viewModel::clearDownloadError,
    )
}

@Composable
private fun UpdateCardContent(
    state: UpdateState,
    showDismiss: Boolean,
    onNotes: () -> Unit,
    onUpdate: () -> Unit,
    onDismiss: () -> Unit,
    onCancel: () -> Unit,
    onCloseError: () -> Unit,
) {
    val tone = state.tone()
    val release = state.available?.release
    Column(verticalArrangement = Arrangement.spacedBy(7.dp)) {
        when (val download = state.download) {
            is DownloadStatus.Downloading -> {
                PassBannerRow(
                    title = "downloading v${release?.versionName.orEmpty()}… ${download.percent}%",
                    tone = tone,
                ) { PassSmallButton("cancel", PassColorsDark.TextDim, ghost = true, onClick = onCancel) }
                ProgressBar(download.percent / 100f, tone)
            }

            DownloadStatus.Verifying -> {
                PassBannerRow(title = "verifying sha-256…", tone = tone) {}
                ProgressBar(1f, tone)
            }

            DownloadStatus.Installing -> {
                PassBannerRow(title = "waiting for android installer…", tone = tone) {}
                ProgressBar(1f, tone)
            }

            is DownloadStatus.Failed -> {
                PassBannerRow(title = download.message, sub = "tap retry or check the github release", tone = tone) {
                    PassSmallButton("retry", tone, onClick = onUpdate)
                    CloseButton(onCloseError)
                }
            }

            DownloadStatus.Idle -> {
                if (release != null) {
                    PassBannerRow(
                        title = "v${release.versionName} available",
                        sub = "current: v${state.installed.versionName} · ${state.channel.label}",
                        tone = tone,
                    ) {
                        PassSmallButton("notes", PassColorsDark.TextDim, ghost = true, onClick = onNotes)
                        PassSmallButton("update", tone, onClick = onUpdate)
                        if (showDismiss) CloseButton(onDismiss)
                    }
                }
            }
        }
    }
}

@Composable
private fun CloseButton(onClick: () -> Unit) {
    Text(
        "✕",
        style = PassType.Body.copy(color = PassColorsDark.TextDim),
        modifier =
            Modifier
                .clickable(onClickLabel = "dismiss", onClick = onClick)
                .padding(horizontal = 4.dp, vertical = 2.dp),
    )
}

@Composable
private fun ProgressBar(
    fraction: Float,
    tone: Color,
) {
    Box(
        modifier =
            Modifier
                .fillMaxWidth()
                .height(4.dp)
                .background(PassColorsDark.Border, PassShapes.extraSmall),
    ) {
        Box(
            modifier =
                Modifier
                    .fillMaxWidth(fraction.coerceIn(0f, 1f))
                    .height(4.dp)
                    .background(tone, PassShapes.extraSmall),
        )
    }
}

/**
 * The release notes sheet and the sheet that asks for the "install unknown apps"
 * permission. The screen owns [notesOpen], because only a tap on `notes` opens it.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun UpdateSheets(
    state: UpdateState,
    viewModel: UpdateViewModel,
    notesOpen: Boolean,
    onCloseNotes: () -> Unit,
) {
    val update = state.available
    if (notesOpen && update != null) {
        PassBottomSheet(onDismissRequest = onCloseNotes) {
            ReleaseNotesContent(
                update = update,
                tone = state.tone(),
                onInstall = {
                    onCloseNotes()
                    viewModel.startUpdate()
                },
            )
        }
    }

    val context = LocalContext.current
    val permissionLauncher =
        rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
            viewModel.onInstallPermissionResult()
        }
    if (state.askInstallPermission) {
        PassBottomSheet(onDismissRequest = viewModel::dismissInstallPermission) {
            InstallPermissionContent(
                onCancel = viewModel::dismissInstallPermission,
                onOpenSettings = {
                    val forApp =
                        Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, "package:${context.packageName}".toUri())
                    try {
                        permissionLauncher.launch(forApp)
                    } catch (_: ActivityNotFoundException) {
                        // Some devices have no screen for one app. Open the list of all apps.
                        permissionLauncher.launch(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES))
                    }
                },
            )
        }
    }
}

@Composable
private fun ReleaseNotesContent(
    update: AvailableUpdate,
    tone: Color,
    onInstall: () -> Unit,
) {
    val release = update.release
    Column(
        modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 20.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(
            "v${release.versionName} · release notes",
            style = PassType.Body.copy(color = tone, fontWeight = FontWeight.Bold),
        )
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .heightIn(max = 320.dp)
                    .background(PassColorsDark.Surface, PassShapes.small)
                    .border(1.dp, PassColorsDark.Border, PassShapes.small)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 10.dp, vertical = 9.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            val entries = update.notes.ifEmpty { listOf(VersionNotes(release.versionCode, release.versionName, "")) }
            val showHeaders = entries.size > 1
            entries.forEachIndexed { index, entry ->
                if (index > 0) HorizontalDivider(color = PassColorsDark.Border, thickness = 1.dp)
                val body = if (showHeaders) stripWhatsChangedHeading(entry.notes) else entry.notes
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    if (showHeaders) {
                        Text(
                            "v${entry.versionName}",
                            style = PassType.Caption.copy(color = tone, fontWeight = FontWeight.Bold),
                        )
                    }
                    Text(
                        body.ifBlank { "no release notes" },
                        style = PassType.Caption.copy(color = PassColorsDark.TextPrimary),
                    )
                }
            }
        }
        val size = formatSize(release.apkSizeBytes)
        Text(
            if (size == null) "download & install" else "download & install ($size)",
            style = PassType.Body.copy(color = tone, fontWeight = FontWeight.SemiBold),
            textAlign = TextAlign.Center,
            modifier =
                Modifier
                    .fillMaxWidth()
                    .background(tone.copy(alpha = 0.12f), PassShapes.small)
                    .border(1.dp, tone, PassShapes.small)
                    .clickable(onClick = onInstall)
                    .padding(vertical = 10.dp),
        )
    }
}

@Composable
private fun InstallPermissionContent(
    onCancel: () -> Unit,
    onOpenSettings: () -> Unit,
) {
    Column(
        modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 20.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text("allow app installs", style = PassType.Body.copy(color = PassColorsDark.Accent, fontWeight = FontWeight.Bold))
        Text(
            "android asks once for permission, so that pass.android can give verified apks to the system installer.",
            style = PassType.Caption.copy(color = PassColorsDark.TextPrimary),
        )
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            PassSmallButton("cancel", PassColorsDark.TextDim, ghost = true, onClick = onCancel)
            Spacer(Modifier.padding(start = 6.dp))
            PassSmallButton("open settings → allow", PassColorsDark.Accent, onClick = onOpenSettings)
        }
    }
}

internal fun formatSize(bytes: Long): String? = if (bytes <= 0) null else String.format(Locale.ROOT, "%.1f mb", bytes / 1_048_576.0)

private val WHATS_CHANGED_HEADING = Regex("""^##\s+what['’]s changed\s*(\n|$)""", RegexOption.IGNORE_CASE)

private fun stripWhatsChangedHeading(notes: String): String = notes.replaceFirst(WHATS_CHANGED_HEADING, "").trim()

// ── Previews ─────────────────────────────────────────────────────────────────────

private val previewRelease =
    AppRelease(
        versionCode = 26112800,
        versionName = "0.4.0",
        tag = "v0.4.0",
        prerelease = false,
        notes = "- card entry autofill improvements\n- sha-256 verified in-app updates",
        apkUrl = "",
        apkSizeBytes = 6_400_000,
        sha256Url = "",
    )

@Composable
private fun PreviewCard(state: UpdateState) {
    Box(Modifier.background(PassColorsDark.Background).padding(16.dp)) {
        Box(
            Modifier
                .fillMaxWidth()
                .background(PassColorsDark.Surface, PassShapes.small)
                .border(1.dp, state.tone().copy(alpha = 0.45f), PassShapes.small)
                .padding(horizontal = 10.dp, vertical = 9.dp),
        ) {
            UpdateCardContent(state, showDismiss = true, onNotes = {}, onUpdate = {}, onDismiss = {}, onCancel = {}, onCloseError = {})
        }
    }
}

private val previewUpdate =
    AvailableUpdate(
        release = previewRelease,
        notes = listOf(previewRelease.toVersionNotes()),
    )

@Preview(name = "update · stable")
@Composable
private fun StableUpdatePreview() {
    PreviewCard(UpdateState(InstalledVersion(4, "0.3.0"), available = previewUpdate))
}

@Preview(name = "update · nightly")
@Composable
private fun NightlyUpdatePreview() {
    val nightlyRelease = previewRelease.copy(versionName = "0.3.0-nightly.26112814", prerelease = true)
    PreviewCard(
        UpdateState(
            InstalledVersion(4, "0.3.0"),
            channel = UpdateChannel.NIGHTLY,
            available = AvailableUpdate(nightlyRelease, listOf(nightlyRelease.toVersionNotes())),
        ),
    )
}

@Preview(name = "update · downloading")
@Composable
private fun DownloadingPreview() {
    PreviewCard(UpdateState(InstalledVersion(4, "0.3.0"), available = previewUpdate, download = DownloadStatus.Downloading(42)))
}

@Preview(name = "update · checksum mismatch")
@Composable
private fun ChecksumMismatchPreview() {
    PreviewCard(
        UpdateState(
            InstalledVersion(4, "0.3.0"),
            available = previewUpdate,
            download = DownloadStatus.Failed(UpdateManager.CHECKSUM_MISMATCH),
        ),
    )
}
