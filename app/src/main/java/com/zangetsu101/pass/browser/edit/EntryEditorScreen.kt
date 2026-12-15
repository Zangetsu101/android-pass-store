// SPDX-License-Identifier: GPL-3.0-or-later
package com.zangetsu101.pass.browser.edit

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import com.zangetsu101.pass.browser.detail.EntryDetailViewModel
import com.zangetsu101.pass.browser.editor.CardNumberField
import com.zangetsu101.pass.browser.editor.CustomizePanel
import com.zangetsu101.pass.browser.editor.DiscardChangesDialog
import com.zangetsu101.pass.browser.editor.EditorTopBar
import com.zangetsu101.pass.browser.editor.NotesEditor
import com.zangetsu101.pass.browser.editor.PasswordCard
import com.zangetsu101.pass.browser.editor.PasswordStatus
import com.zangetsu101.pass.browser.editor.SaveFooter
import com.zangetsu101.pass.browser.editor.saveLineSummary
import com.zangetsu101.pass.browser.platform.LocalEntryUnlocker
import com.zangetsu101.pass.decryption.noteLineCount
import com.zangetsu101.pass.ui.components.PassScaffold
import com.zangetsu101.pass.ui.theme.PassColorsDark
import com.zangetsu101.pass.ui.theme.PassShapes
import com.zangetsu101.pass.ui.theme.PassType

@Composable
internal fun EntryEditorScreen(
    editor: EntryEditorState,
    viewModel: EntryDetailViewModel,
) {
    val path = editor.path
    val type = editor.type
    val noteLines = noteLineCount(editor.notes)
    var revealed by remember { mutableStateOf(false) }
    var customizeOpen by rememberSaveable { mutableStateOf(false) }
    val unlocker = LocalEntryUnlocker.current
    var confirmDiscard by remember { mutableStateOf(false) }
    val back = {
        if (!editor.saving) {
            if (editor.changed) confirmDiscard = true else viewModel.discardEditor()
        }
    }
    BackHandler(onBack = back)

    // The safeDrawing insets include the IME, so the footer stays above the keyboard.
    PassScaffold(contentWindowInsets = WindowInsets.safeDrawing) { padding ->
        Column(
            Modifier
                .padding(padding)
                .consumeWindowInsets(padding)
                .fillMaxSize(),
        ) {
            EditorTopBar(title = "edit entry", path = path, enabled = !editor.saving, onBack = back)
            HorizontalDivider(color = PassColorsDark.Border, thickness = 1.dp)
            Column(
                modifier =
                    Modifier
                        .weight(1f)
                        .verticalScroll(rememberScrollState())
                        .padding(start = 18.dp, end = 18.dp, top = 14.dp, bottom = 12.dp),
            ) {
                when (val secret = editor.secretDraft) {
                    is SecretDraft.CardNumber -> {
                        CardNumberField(secret.digits, enabled = !editor.saving, onChange = viewModel::updateEditorCardNumber)
                    }

                    is SecretDraft.Password -> {
                        PasswordCard(
                            password = secret.draft.password,
                            status =
                                when {
                                    secret.draft.generated -> PasswordStatus.Generated
                                    editor.secretChanged -> PasswordStatus.Typed
                                    else -> null
                                },
                            strength = secret.draft.strength,
                            enabled = !editor.saving,
                            revealed = revealed,
                            onToggleReveal = { revealed = !revealed },
                            onPasswordChange = viewModel::updateEditorPassword,
                            onRegenerate = {
                                revealed = true
                                viewModel.regenerateEditorPassword()
                            },
                            onCopy = viewModel::copyEditorPassword,
                        )
                        Spacer(Modifier.height(8.dp))
                        CustomizePanel(
                            settings = secret.draft.settings,
                            open = customizeOpen,
                            enabled = !editor.saving,
                            onToggleOpen = { customizeOpen = !customizeOpen },
                            onChange = {
                                revealed = true
                                viewModel.updateEditorGenerator(it)
                            },
                        )
                    }
                }
                Spacer(Modifier.height(12.dp))
                HorizontalDivider(color = PassColorsDark.Border, thickness = 1.dp)
                Spacer(Modifier.height(12.dp))
                NotesEditor(
                    path = path,
                    notes = editor.notes,
                    lineCount = noteLines,
                    type = type,
                    enabled = !editor.saving,
                    onNotesChange = viewModel::updateEditorNotes,
                )
                if (editor.hasOtp) {
                    Spacer(Modifier.height(16.dp))
                    OtpStatusRow(AnnotatedString("otp · kept as-is"))
                }
            }
            SaveFooter(
                command = editor.plan.command,
                lineSummary = saveLineSummary(noteLines, type),
                enabled = editor.changed && !editor.saving,
                saving = editor.saving,
                error = editor.error,
                onSave = { viewModel.saveEditor(unlocker) },
            )
        }
    }

    if (confirmDiscard) {
        DiscardChangesDialog(
            title = "discard changes to $path?",
            onDiscard = viewModel::discardEditor,
            onKeepEditing = { confirmDiscard = false },
        )
    }
}

@Composable
internal fun OtpStatusRow(text: AnnotatedString) {
    Text(
        text,
        style = PassType.Caption,
        modifier =
            Modifier
                .fillMaxWidth()
                .border(1.dp, PassColorsDark.Border, PassShapes.small)
                .padding(horizontal = 10.dp, vertical = 8.dp),
    )
}
