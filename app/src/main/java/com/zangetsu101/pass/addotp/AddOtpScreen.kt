// SPDX-License-Identifier: GPL-3.0-or-later
package com.zangetsu101.pass.addotp

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import com.zangetsu101.pass.browser.create.PathField
import com.zangetsu101.pass.browser.detail.DecryptedActions
import com.zangetsu101.pass.browser.detail.DecryptedContent
import com.zangetsu101.pass.browser.detail.ErrorMessage
import com.zangetsu101.pass.browser.detail.NotesSkeleton
import com.zangetsu101.pass.browser.detail.OtpCard
import com.zangetsu101.pass.browser.detail.SecretSkeleton
import com.zangetsu101.pass.browser.edit.OtpStatusRow
import com.zangetsu101.pass.browser.editor.EditorTopBar
import com.zangetsu101.pass.browser.editor.SaveFooter
import com.zangetsu101.pass.browser.platform.LocalEntryUnlocker
import com.zangetsu101.pass.browser.platform.OnResumedChanged
import com.zangetsu101.pass.browser.unlock.UnlockState
import com.zangetsu101.pass.otp.OtpLabel
import com.zangetsu101.pass.passstore.type
import com.zangetsu101.pass.ui.components.PassPrimaryButton
import com.zangetsu101.pass.ui.components.PassScaffold
import com.zangetsu101.pass.ui.components.PassSecondaryButton
import com.zangetsu101.pass.ui.theme.PassColorsDark
import com.zangetsu101.pass.ui.theme.PassShapes
import com.zangetsu101.pass.ui.theme.PassType

@Composable
internal fun AddOtpForm(
    viewModel: AddOtpViewModel,
    form: AddOtpUiState.Form,
    onClose: () -> Unit,
) {
    val unlocker = LocalEntryUnlocker.current
    val clipboardTimeoutSeconds by viewModel.clipboardTimeoutSeconds.collectAsState()
    BackHandler(enabled = !form.saving, onBack = onClose)
    OnResumedChanged(viewModel, viewModel::onLifecycleChanged)
    val unlock = form.unlock
    val existing = form.target as? OtpTarget.Existing
    form.replaceToConfirm?.let { replaced ->
        ConfirmReplaceDialog(form.path, replaced, onConfirm = viewModel::confirmReplace, onCancel = viewModel::cancelReplace)
    }

    PassScaffold(contentWindowInsets = WindowInsets.safeDrawing) { padding ->
        Column(Modifier.padding(padding).consumeWindowInsets(padding).fillMaxSize()) {
            EditorTopBar(title = "add otp", enabled = !form.saving, onBack = onClose)
            HorizontalDivider(color = PassColorsDark.Border)
            Column(
                Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 18.dp, vertical = 14.dp),
            ) {
                OtpCard(form.otp, form.codeCopied, clipboardTimeoutSeconds, viewModel::copyCode, label = "new otp")
                Spacer(Modifier.height(20.dp))
                TargetPathField(viewModel, form)
                if (existing != null) {
                    Spacer(Modifier.height(20.dp))
                    when (unlock) {
                        is UnlockState.Decrypted -> {
                            DecryptedContent(
                                unlock = unlock,
                                entry = existing.entry,
                                clipboardTimeoutSeconds = clipboardTimeoutSeconds,
                                actions =
                                    DecryptedActions(
                                        onCopySecret = viewModel::copySecret,
                                        onToggleReveal = viewModel::toggleReveal,
                                        onToggleFieldReveal = viewModel::toggleFieldReveal,
                                        onCopyField = viewModel::copyField,
                                    ),
                            ) { form.replacedOtp?.let { ReplacedOtpRow(it) } }
                        }

                        is UnlockState.Failed -> {
                            ErrorMessage(unlock.message)
                        }

                        else -> {
                            SecretSkeleton(existing.entry.type.secretLabel)
                            Spacer(Modifier.height(20.dp))
                            NotesSkeleton()
                        }
                    }
                }
            }
            if (existing != null && unlock !is UnlockState.Decrypted) {
                PassPrimaryButton(
                    onClick = { viewModel.decrypt(unlocker) },
                    label = "decrypt",
                    enabled = unlock !is UnlockState.Decrypting,
                    modifier = Modifier.fillMaxWidth().padding(start = 18.dp, end = 18.dp, top = 10.dp, bottom = 24.dp),
                )
            } else {
                SaveFooter(
                    command = form.command,
                    lineSummary = form.lineSummary,
                    enabled = form.canSave,
                    saving = form.saving,
                    error = form.error,
                    showGlow = true,
                    onSave = viewModel::save,
                )
            }
        }
    }
}

@Composable
private fun TargetPathField(
    viewModel: AddOtpViewModel,
    form: AddOtpUiState.Form,
) {
    val options by viewModel.pathOptions.collectAsState()
    val field = remember(options, form.path, form.otherMatches, form.target) { targetPathField(form, options) }
    PathField(
        input = form.path,
        status = field.status,
        enabled = !form.saving,
        suggestions = field.suggestions,
        onPick = { viewModel.updatePath(if (it.folder) "${it.path}/" else it.path) },
        onChange = viewModel::updatePath,
        tag = field.tag,
    )
}

@Composable
private fun ConfirmReplaceDialog(
    path: String,
    old: OtpLabel,
    onConfirm: () -> Unit,
    onCancel: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onCancel,
        title = { Text("replace the otp of $path?") },
        text = { Text(listOfNotNull(old.name?.let { "was $it" }, "git history keeps the old otp line").joinToString(" · ")) },
        confirmButton = { TextButton(onClick = onConfirm) { Text("replace", color = PassColorsDark.Danger) } },
        dismissButton = { TextButton(onClick = onCancel) { Text("cancel") } },
    )
}

@Composable
private fun ReplacedOtpRow(old: OtpLabel) {
    OtpStatusRow(
        buildAnnotatedString {
            append("otp · ")
            withStyle(SpanStyle(color = PassColorsDark.Warning)) { append("replaced") }
            old.name?.let { append(" · was $it") }
        },
    )
}

@Composable
internal fun AddOtpRejected(
    rejected: AddOtpUiState.Rejected,
    onClose: () -> Unit,
    onSetUp: () -> Unit,
) {
    BackHandler(onBack = onClose)
    PassScaffold(contentWindowInsets = WindowInsets.safeDrawing) { padding ->
        Column(Modifier.padding(padding).consumeWindowInsets(padding).fillMaxSize()) {
            EditorTopBar(title = "add otp", enabled = true, onBack = onClose)
            HorizontalDivider(color = PassColorsDark.Border)
            Column(
                Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 18.dp, vertical = 14.dp),
            ) {
                ErrorMessage(rejected.reason)
                Spacer(Modifier.height(6.dp))
                Text(rejected.detail, style = PassType.Caption.copy(color = PassColorsDark.TextDim))
                if (rejected.label?.name != null) {
                    Spacer(Modifier.height(20.dp))
                    LinkCard(rejected.label)
                }
            }
            Row(
                Modifier.fillMaxWidth().padding(start = 18.dp, end = 18.dp, top = 10.dp, bottom = 24.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (rejected.offerSetUp) {
                    PassSecondaryButton(onClick = onClose, label = "close", modifier = Modifier.weight(1f))
                    PassPrimaryButton(onClick = onSetUp, label = "set up", modifier = Modifier.weight(1f))
                } else {
                    PassPrimaryButton(onClick = onClose, label = "close", modifier = Modifier.weight(1f))
                }
            }
        }
    }
}

@Composable
private fun LinkCard(label: OtpLabel) {
    val rows = listOfNotNull(label.issuer?.let { "issuer" to it }, label.account?.let { "account" to it })
    Text("from the link", style = PassType.Label)
    Spacer(Modifier.height(6.dp))
    Column(
        Modifier
            .fillMaxWidth()
            .clip(PassShapes.small)
            .background(PassColorsDark.Surface)
            .border(1.dp, PassColorsDark.Border2, PassShapes.small),
    ) {
        rows.forEachIndexed { index, (key, value) ->
            if (index > 0) HorizontalDivider(color = PassColorsDark.Border, thickness = 1.dp)
            Row(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 9.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(key, style = PassType.Caption.copy(color = PassColorsDark.TextDim), modifier = Modifier.width(72.dp))
                Text(value, style = PassType.Caption, modifier = Modifier.padding(start = 8.dp))
            }
        }
    }
}
