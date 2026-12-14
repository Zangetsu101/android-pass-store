// SPDX-License-Identifier: GPL-3.0-or-later
package com.zangetsu101.pass.browser.create

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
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
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import com.zangetsu101.pass.browser.editor.CardNumberField
import com.zangetsu101.pass.browser.editor.CustomizePanel
import com.zangetsu101.pass.browser.editor.DiscardChangesDialog
import com.zangetsu101.pass.browser.editor.EditorTopBar
import com.zangetsu101.pass.browser.editor.NotesField
import com.zangetsu101.pass.browser.editor.PasswordCard
import com.zangetsu101.pass.browser.editor.PasswordStatus
import com.zangetsu101.pass.browser.editor.SaveFooter
import com.zangetsu101.pass.browser.editor.saveLineSummary
import com.zangetsu101.pass.passstore.EntryType
import com.zangetsu101.pass.ui.components.PassScaffold
import com.zangetsu101.pass.ui.theme.PassColorsDark
import com.zangetsu101.pass.ui.theme.PassType

@Composable
internal fun NewEntryScreen(
    viewModel: NewEntryViewModel,
    onBack: () -> Unit,
    onOpenEntry: ((String) -> Unit)? = null,
    onSaved: (String) -> Unit,
) {
    var edited by rememberSaveable { mutableStateOf(false) }
    var revealed by remember { mutableStateOf(true) }
    var discardAction by remember { mutableStateOf<(() -> Unit)?>(null) }
    val state by viewModel.state.collectAsState()
    val draft = state.draft
    val enabled = state.enabled

    fun leave(
        confirmDiscard: Boolean,
        action: () -> Unit,
    ) {
        if (!enabled) return
        if (confirmDiscard) discardAction = action else action()
    }

    val back = { leave(state.changed, onBack) }
    BackHandler(onBack = back)
    LaunchedEffect(state.savedPath) { state.savedPath?.let(onSaved) }

    PassScaffold(contentWindowInsets = WindowInsets.safeDrawing) { padding ->
        Column(Modifier.padding(padding).consumeWindowInsets(padding).fillMaxSize()) {
            EditorTopBar(title = "new entry", enabled = enabled, onBack = back) {
                if (state.allowTypeSwitch) EntryTypeToggle(draft.type, enabled, viewModel::selectType)
            }
            HorizontalDivider(color = PassColorsDark.Border)
            Column(
                Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 18.dp, vertical = 14.dp),
            ) {
                EntryPathField(
                    input = state.pathInput,
                    hint = state.pathHint,
                    error = state.pathError,
                    exists = state.pathExists,
                    enabled = enabled,
                    suggestions = state.suggestions,
                    cardWarning = state.cardFolderWarning,
                    onAddCardFolder = { viewModel.updatePath("cards/${state.path.value}") },
                    onPick = { suggestion ->
                        if (suggestion.folder) {
                            viewModel.updatePath("${suggestion.path}/")
                        } else {
                            onOpenEntry?.let { open -> leave(edited || state.changed) { open("${suggestion.path}.gpg") } }
                        }
                    },
                    onChange = {
                        edited = true
                        viewModel.updatePath(it)
                    },
                )
                Spacer(Modifier.height(20.dp))
                if (draft.type == EntryType.Card) {
                    CardNumberField(
                        digits = draft.cardNumber,
                        enabled = enabled,
                        onChange = {
                            edited = true
                            viewModel.updateCardNumber(it)
                        },
                    )
                } else {
                    LoginPasswordFields(viewModel, draft, enabled, revealed, onToggleReveal = { revealed = !revealed }, onEdit = {
                        edited =
                            true
                    })
                }
                Spacer(Modifier.height(12.dp))
                HorizontalDivider(color = PassColorsDark.Border)
                Spacer(Modifier.height(12.dp))
                NotesToggle(
                    open = draft.notesOpen,
                    lineCount = state.noteLineCount,
                    type = draft.type,
                    enabled = enabled,
                    onToggle = viewModel::toggleNotes,
                )
                if (draft.notesOpen) {
                    Spacer(Modifier.height(6.dp))
                    NotesField(
                        path = state.path.value,
                        notes = draft.notes,
                        enabled = enabled,
                        type = draft.type,
                        onNotesChange = {
                            edited = true
                            viewModel.updateNotes(it)
                        },
                    )
                }
            }
            SaveFooter(
                command = state.savePlan.command,
                lineSummary = saveLineSummary(state.noteLineCount, draft.type),
                enabled = state.canSave,
                saving = state.saving,
                error = state.footerError,
                showGlow = true,
                onSave = viewModel::save,
            )
        }
    }

    discardAction?.let { action ->
        DiscardChangesDialog(
            title = "discard changes?",
            onDiscard = {
                discardAction = null
                action()
            },
            onKeepEditing = { discardAction = null },
        )
    }
    state.replacement?.let { request ->
        AlertDialog(
            onDismissRequest = viewModel::cancelReplace,
            title = { Text("replace ${request.path.value}?") },
            text = { Text("its notes and otp lines will be lost") },
            confirmButton = {
                TextButton(
                    enabled = state.canSave,
                    onClick = viewModel::replace,
                ) { Text("replace") }
            },
            dismissButton = { TextButton(onClick = viewModel::cancelReplace) { Text("cancel") } },
        )
    }
}

/** The password of a login, with the generator and the copy toggle. A card has none of them. */
@Composable
private fun LoginPasswordFields(
    viewModel: NewEntryViewModel,
    draft: NewEntryDraft,
    enabled: Boolean,
    revealed: Boolean,
    onToggleReveal: () -> Unit,
    onEdit: () -> Unit,
) {
    var customizeOpen by rememberSaveable { mutableStateOf(false) }
    val passwordDraft = draft.passwordDraft
    PasswordCard(
        password = passwordDraft.password,
        status = if (passwordDraft.generated) PasswordStatus.Generated else PasswordStatus.Typed,
        strength = passwordDraft.strength,
        enabled = enabled,
        revealed = revealed,
        onToggleReveal = onToggleReveal,
        onPasswordChange = {
            onEdit()
            viewModel.updatePassword(it)
        },
        onRegenerate = viewModel::regenerate,
        onCopy = viewModel::copyPassword,
        glow = true,
    )
    Spacer(Modifier.height(8.dp))
    CustomizePanel(
        settings = passwordDraft.settings,
        open = customizeOpen,
        enabled = enabled,
        onToggleOpen = { customizeOpen = !customizeOpen },
        onChange = viewModel::updateGenerator,
    )
    Spacer(Modifier.height(12.dp))
    CopyAfterSaveRow(on = draft.copyAfterSave, enabled = enabled, onToggle = viewModel::toggleCopyAfterSave)
}

@Composable
private fun NotesToggle(
    open: Boolean,
    lineCount: Int,
    type: EntryType,
    enabled: Boolean,
    onToggle: () -> Unit,
) {
    Text(
        buildAnnotatedString {
            append(if (open) "− " else "+ ")
            append(
                when {
                    type == EntryType.Card -> "card details"
                    open || lineCount > 0 -> "notes"
                    else -> "notes / username"
                },
            )
            if (lineCount > 0) {
                withStyle(SpanStyle(color = PassColorsDark.Accent)) {
                    append(" · $lineCount line")
                    if (lineCount > 1) append("s")
                }
            }
        },
        style =
            PassType.Caption.copy(
                color = if (open || lineCount > 0) PassColorsDark.TextPrimary else PassColorsDark.TextDim,
            ),
        modifier =
            Modifier
                .fillMaxWidth()
                .clickable(enabled = enabled, role = Role.Button, onClick = onToggle)
                .padding(vertical = 8.dp),
    )
}
