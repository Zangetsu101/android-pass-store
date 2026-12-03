// SPDX-License-Identifier: GPL-3.0-or-later
package com.zangetsu101.pass.browser

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.zangetsu101.pass.decryption.noteLineCount
import com.zangetsu101.pass.passstore.EntryPath
import com.zangetsu101.pass.ui.components.PassScaffold
import com.zangetsu101.pass.ui.components.PassTag
import com.zangetsu101.pass.ui.theme.PassColorsDark
import com.zangetsu101.pass.ui.theme.PassShapes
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
    val entries by viewModel.entries.collectAsState()
    val folders by viewModel.folders.collectAsState()
    val options = remember(entries, folders) { EntryPathOptions(entries.map { it.path.removeSuffix(".gpg") }, folders) }
    val pathInput by viewModel.pathInput.collectAsState()
    val path = remember(pathInput) { EntryPath(pathInput) }
    val pathCheck by viewModel.pathCheck.collectAsState()
    // The save button follows the last result, also while it is pending, so it does not flicker as the user types.
    val check = pathCheck.result
    val currentCheck = pathCheck.resultFor(path)
    val exists =
        when (currentCheck) {
            is InsertPathCheck.Existing -> true
            InsertPathCheck.Available -> false
            else -> entries.any { it.path == path.filePath }
        }
    val draft = viewModel.draft
    val fromBrowser = draft.origin == NewEntryOrigin.Browser
    val error =
        draft.pathError(path, exists)?.takeIf { path.value.isNotEmpty() }
            ?: (check as? InsertPathCheck.Unavailable)?.message
    val enabled = !viewModel.saving && viewModel.savedPath == null
    val canSave =
        enabled &&
            (check == InsertPathCheck.Available || check is InsertPathCheck.Existing) && draft.canSave(path, exists)
    val noteLines = noteLineCount(draft.notes)
    val suggestions =
        remember(options, path, fromBrowser) {
            options.suggestions(path).filter { it.folder || fromBrowser }
        }
    val card = draft.type == EntryType.Card

    val changed = draft.changed(pathInput)

    fun leave(
        confirmDiscard: Boolean,
        action: () -> Unit,
    ) {
        if (!enabled) return
        if (confirmDiscard) discardAction = action else action()
    }

    val back = { leave(changed, onBack) }
    BackHandler(onBack = back)
    LaunchedEffect(viewModel.savedPath) { viewModel.savedPath?.let(onSaved) }

    PassScaffold(contentWindowInsets = WindowInsets.safeDrawing) { padding ->
        Column(Modifier.padding(padding).consumeWindowInsets(padding).fillMaxSize()) {
            EditorTopBar(title = "new entry", enabled = enabled, onBack = back) {
                if (fromBrowser) EntryTypeToggle(draft.type, enabled, viewModel::selectType)
            }
            HorizontalDivider(color = PassColorsDark.Border)
            Column(
                Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 18.dp, vertical = 14.dp),
            ) {
                EntryPathField(
                    input = pathInput,
                    hint = options.hint(path),
                    error = error,
                    exists = exists,
                    enabled = enabled,
                    suggestions = suggestions,
                    cardWarning = draft.cardFolderWarning(path),
                    onAddCardFolder = { viewModel.updatePath("cards/${path.value}") },
                    onPick = { suggestion ->
                        if (suggestion.folder) {
                            viewModel.updatePath("${suggestion.path}/")
                        } else {
                            onOpenEntry?.let { open -> leave(edited || changed) { open("${suggestion.path}.gpg") } }
                        }
                    },
                    onChange = {
                        edited = true
                        viewModel.updatePath(it)
                    },
                )
                Spacer(Modifier.height(20.dp))
                if (card) {
                    CardNumberField(
                        digits = draft.cardNumber,
                        enabled = enabled,
                        onChange = {
                            edited = true
                            viewModel.updateCardNumber(it)
                        },
                    )
                } else {
                    LoginPasswordFields(viewModel, enabled, revealed, onToggleReveal = { revealed = !revealed }, onEdit = { edited = true })
                }
                Spacer(Modifier.height(12.dp))
                HorizontalDivider(color = PassColorsDark.Border)
                Spacer(Modifier.height(12.dp))
                NotesToggle(
                    open = draft.notesOpen,
                    lineCount = noteLines,
                    type = draft.type,
                    enabled = enabled,
                    onToggle = viewModel::toggleNotes,
                )
                if (draft.notesOpen) {
                    Spacer(Modifier.height(6.dp))
                    NotesField(
                        path = path.value,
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
                command = draft.plan(path, exists).command,
                lineSummary = saveLineSummary(noteLines, draft.type),
                enabled = canSave,
                saving = viewModel.saving,
                error = viewModel.error ?: draft.notesError,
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
    viewModel.replacement?.let { request ->
        AlertDialog(
            onDismissRequest = viewModel::cancelReplace,
            title = { Text("replace ${request.path.value}?") },
            text = { Text("its notes and otp lines will be lost") },
            confirmButton = {
                TextButton(
                    enabled = canSave,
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
    enabled: Boolean,
    revealed: Boolean,
    onToggleReveal: () -> Unit,
    onEdit: () -> Unit,
) {
    var customizeOpen by rememberSaveable { mutableStateOf(false) }
    val passwordDraft = viewModel.draft.passwordDraft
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
    CopyAfterSaveRow(on = viewModel.draft.copyAfterSave, enabled = enabled, onToggle = viewModel::toggleCopyAfterSave)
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

@Composable
private fun EntryPathField(
    input: String,
    hint: String,
    error: String?,
    exists: Boolean,
    enabled: Boolean,
    suggestions: List<PathSuggestion>,
    cardWarning: Boolean,
    onAddCardFolder: () -> Unit,
    onPick: (PathSuggestion) -> Unit,
    onChange: (String) -> Unit,
) {
    PathField(
        input = input,
        status =
            when {
                error != null -> PathStatus(error, PathTone.Error)
                exists -> PathStatus("already exists · saving overwrites it (-f)", PathTone.Warning)
                suggestions.isEmpty() -> PathStatus(hint)
                else -> PathStatus(null)
            },
        enabled = enabled,
        suggestions = suggestions,
        onPick = onPick,
        onChange = onChange,
    )
    if (cardWarning) CardFolderWarning(enabled, onAddCardFolder)
}

internal enum class PathTone { Normal, Warning, Error }

/** The line under the path field. [tone] also sets the color of the field border. */
internal data class PathStatus(
    val message: String?,
    val tone: PathTone = PathTone.Normal,
)

/** The store path field with its suggestions and the line under it. A [tag] shows at the end of the field. */
@Composable
internal fun PathField(
    input: String,
    status: PathStatus,
    enabled: Boolean,
    suggestions: List<PathSuggestion>,
    onPick: (PathSuggestion) -> Unit,
    onChange: (String) -> Unit,
    tag: String? = null,
) {
    var typed by remember { mutableStateOf(TextFieldValue(input)) }
    val value = typed.syncedWith(input)
    val borderColor =
        when (status.tone) {
            PathTone.Normal -> PassColorsDark.Border2
            PathTone.Warning -> PassColorsDark.Warning
            PathTone.Error -> PassColorsDark.Danger
        }
    Text("store path", style = PassType.Label)
    Spacer(Modifier.height(6.dp))
    Column(
        Modifier
            .fillMaxWidth()
            .clip(PassShapes.small)
            .border(1.dp, borderColor, PassShapes.small),
    ) {
        BasicTextField(
            value = value,
            onValueChange = {
                typed = it
                if (it.text != input) onChange(it.text)
            },
            enabled = enabled,
            singleLine = true,
            keyboardOptions = KeyboardOptions(autoCorrectEnabled = false),
            textStyle = PassType.Body.copy(fontSize = 12.sp),
            cursorBrush = SolidColor(PassColorsDark.Accent),
            modifier =
                Modifier
                    .fillMaxWidth()
                    .background(PassColorsDark.Surface)
                    .padding(horizontal = 12.dp, vertical = 9.dp)
                    .semantics { contentDescription = "entry path" },
            decorationBox = { field ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.weight(1f)) {
                        if (input.isEmpty()) {
                            Text(
                                "github.com  or  dev/github",
                                style = PassType.Caption.copy(color = PassColorsDark.TextFaint),
                            )
                        }
                        field()
                    }
                    if (tag != null) PassTag(tag, Modifier.padding(start = 8.dp))
                }
            },
        )
        if (suggestions.isNotEmpty()) {
            HorizontalDivider(color = borderColor)
            PathSuggestions(suggestions, enabled, onPick)
        }
    }
    if (status.message != null) {
        Text(
            text = status.message,
            style = PassType.Caption.copy(fontSize = 9.sp),
            color = if (status.tone == PathTone.Normal) PassColorsDark.TextDim else borderColor,
            modifier = Modifier.padding(top = 6.dp),
        )
    }
}

@Composable
private fun PathSuggestions(
    suggestions: List<PathSuggestion>,
    enabled: Boolean,
    onPick: (PathSuggestion) -> Unit,
) {
    Column(Modifier.fillMaxWidth().background(PassColorsDark.Raised)) {
        suggestions.take(3).forEachIndexed { index, suggestion ->
            if (index > 0) HorizontalDivider(color = PassColorsDark.Border)
            Row(
                Modifier
                    .fillMaxWidth()
                    .clickable(enabled = enabled, role = Role.Button, onClick = { onPick(suggestion) })
                    .padding(horizontal = 12.dp, vertical = 7.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    buildAnnotatedString {
                        append(suggestion.path.substring(0, suggestion.match.first))
                        withStyle(SpanStyle(color = PassColorsDark.Accent)) {
                            append(suggestion.path.substring(suggestion.match))
                        }
                        append(suggestion.path.substring(suggestion.match.last + 1))
                        if (suggestion.folder) append("/")
                    },
                    style = PassType.Body.copy(fontSize = 11.sp),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                val caption = PassType.Caption.copy(fontSize = 9.sp)
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(3.dp),
                ) {
                    Text(if (suggestion.folder) "folder" else "exists", style = caption)
                    if (suggestion.folder) FolderCompletionIcon()
                }
            }
        }
        if (suggestions.size > 3) {
            HorizontalDivider(color = PassColorsDark.Border)
            Text(
                "+${suggestions.size - 3} more · keep typing",
                style = PassType.Caption.copy(fontSize = 9.sp),
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 5.dp),
            )
        }
    }
}

@Composable
private fun FolderCompletionIcon() {
    Canvas(Modifier.size(width = 10.dp, height = 9.dp)) {
        val width = size.width
        val height = size.height
        val color = PassColorsDark.TextDim
        val stroke = 1.dp.toPx()
        val arrow =
            Path().apply {
                moveTo(width * 0.2f, height * 0.3f)
                lineTo(width * 0.7f, height * 0.3f)
                moveTo(width * 0.5f, height * 0.1f)
                lineTo(width * 0.7f, height * 0.3f)
                lineTo(width * 0.5f, height * 0.5f)
                moveTo(width * 0.8f, height * 0.7f)
                lineTo(width * 0.3f, height * 0.7f)
                moveTo(width * 0.5f, height * 0.5f)
                lineTo(width * 0.3f, height * 0.7f)
                lineTo(width * 0.5f, height * 0.9f)
            }
        drawPath(arrow, color, style = Stroke(stroke))
        drawLine(color, Offset(width * 0.9f, 0f), Offset(width * 0.9f, height * 0.5f), stroke)
        drawLine(color, Offset(width * 0.1f, height * 0.5f), Offset(width * 0.1f, height), stroke)
    }
}
