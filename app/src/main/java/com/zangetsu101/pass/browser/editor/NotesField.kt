// SPDX-License-Identifier: GPL-3.0-or-later
package com.zangetsu101.pass.browser.editor

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import com.zangetsu101.pass.decryption.noteKey
import com.zangetsu101.pass.passstore.EntryPath
import com.zangetsu101.pass.passstore.EntryType
import com.zangetsu101.pass.ui.theme.PassColorsDark
import com.zangetsu101.pass.ui.theme.PassShapes
import com.zangetsu101.pass.ui.theme.PassType

@Composable
internal fun NotesEditor(
    path: String,
    notes: String,
    lineCount: Int,
    type: EntryType,
    enabled: Boolean,
    onNotesChange: (String) -> Unit,
) {
    Row(verticalAlignment = Alignment.Bottom) {
        Text(if (type == EntryType.Card) "card details" else "notes", style = PassType.Label)
        if (lineCount > 0) {
            Text(
                " · $lineCount line${if (lineCount > 1) "s" else ""}",
                style = PassType.Caption.copy(color = PassColorsDark.Accent),
            )
        }
    }
    Spacer(Modifier.height(6.dp))
    NotesField(path, notes, enabled, type, onNotesChange)
}

/** The notes of an entry, with chips that add common `key: ` lines for the entry at [path]. */
@Composable
internal fun NotesField(
    path: String,
    notes: String,
    enabled: Boolean,
    type: EntryType,
    onNotesChange: (String) -> Unit,
) {
    val card = type == EntryType.Card
    var typed by remember { mutableStateOf(TextFieldValue(notes)) }
    val value = typed.syncedWith(notes)
    val focusRequester = remember { FocusRequester() }
    NoteChipRow(
        chips = noteChips(path, notes, type),
        enabled = enabled,
        onAdd = { key ->
            onNotesChange(addNoteKey(notes, key))
            focusRequester.requestFocus()
        },
    )
    Spacer(Modifier.height(6.dp))
    Column(
        modifier =
            Modifier
                .fillMaxWidth()
                .background(PassColorsDark.Surface, PassShapes.small)
                .border(1.dp, PassColorsDark.Border2, PassShapes.small),
    ) {
        Row(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .dashedBottomBorder(PassColorsDark.Border2)
                    .padding(horizontal = 10.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                "••••••••••",
                style = PassType.Caption.copy(letterSpacing = 0.1.em),
                modifier = Modifier.weight(1f),
            )
            Text("line 1 · ${type.secretLabel}", style = PassType.Caption)
        }
        BasicTextField(
            value = value,
            onValueChange = {
                typed = it
                if (it.text != notes) onNotesChange(it.text)
            },
            enabled = enabled,
            singleLine = false,
            minLines = 3,
            textStyle = PassType.Body,
            cursorBrush = SolidColor(PassColorsDark.Accent),
            keyboardOptions = KeyboardOptions(autoCorrectEnabled = false),
            modifier =
                Modifier
                    .fillMaxWidth()
                    .focusRequester(focusRequester)
                    .padding(horizontal = 10.dp, vertical = 8.dp)
                    .semantics { contentDescription = "edit notes" },
            decorationBox = { innerTextField ->
                Box {
                    if (notes.isEmpty()) {
                        Text(
                            "tap a chip, or write anything" + if (card) "" else "\nrecovery codes, security answers…",
                            style = PassType.Body.copy(color = PassColorsDark.TextFaint),
                        )
                    }
                    innerTextField()
                }
            },
        )
    }
    Spacer(Modifier.height(6.dp))
    Text("saved as typed · key: value lines get their own copy row", style = PassType.Caption)
}

/** A chip above the notes editor that adds a `key: ` line. It is [used] when the notes have that key. */
internal data class NoteChip(
    val key: String,
    val used: Boolean,
)

/** In a Flat Store, such as `github.com`, the path already gives the URL, so there is no `url` chip. */
internal fun noteChips(
    path: String,
    notes: String,
    type: EntryType,
): List<NoteChip> {
    val keys =
        when {
            type == EntryType.Card -> listOf("cardholder", "cvv", "expiry", "pin")
            EntryPath(path).flatStore -> listOf("username", "email")
            else -> listOf("username", "url", "email")
        }
    val lines = notes.lines()
    return keys.map { key -> NoteChip(key, lines.any { noteKey(it).equals(key, ignoreCase = true) }) }
}

internal fun addNoteKey(
    notes: String,
    key: String,
): String = (if (notes.isEmpty() || notes.endsWith('\n')) notes else notes + "\n") + "$key: "

private class ChipLook(
    val mark: String,
    val text: Color,
    val background: Color,
    val border: Color,
)

private val unusedChip = ChipLook("+ ", PassColorsDark.Accent, PassColorsDark.Surface, PassColorsDark.AccentMid)
private val usedChip = ChipLook("✓ ", PassColorsDark.TextDim, Color.Transparent, PassColorsDark.Border)

@Composable
private fun NoteChipRow(
    chips: List<NoteChip>,
    enabled: Boolean,
    onAdd: (String) -> Unit,
) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        chips.forEach { chip ->
            val look = if (chip.used) usedChip else unusedChip
            Text(
                look.mark + chip.key + ":",
                style = PassType.Caption.copy(color = look.text),
                modifier =
                    Modifier
                        .clip(PassShapes.extraSmall)
                        .background(look.background)
                        .border(1.dp, look.border, PassShapes.extraSmall)
                        .clickable(enabled = enabled && !chip.used, role = Role.Button) { onAdd(chip.key) }
                        .padding(horizontal = 8.dp, vertical = 4.dp),
            )
        }
    }
}

private fun Modifier.dashedBottomBorder(color: Color): Modifier =
    drawBehind {
        val stroke = 1.dp.toPx()
        val y = size.height - stroke / 2
        drawLine(
            color = color,
            start = Offset(0f, y),
            end = Offset(size.width, y),
            strokeWidth = stroke,
            pathEffect = PathEffect.dashPathEffect(floatArrayOf(4.dp.toPx(), 3.dp.toPx())),
        )
    }
