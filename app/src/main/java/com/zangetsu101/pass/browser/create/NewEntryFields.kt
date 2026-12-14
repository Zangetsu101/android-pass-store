// SPDX-License-Identifier: GPL-3.0-or-later
package com.zangetsu101.pass.browser.create

import androidx.compose.foundation.Canvas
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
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
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import com.zangetsu101.pass.browser.editor.captionSmall
import com.zangetsu101.pass.browser.editor.syncedWith
import com.zangetsu101.pass.passstore.EntryType
import com.zangetsu101.pass.ui.components.PassTag
import com.zangetsu101.pass.ui.theme.PassColorsDark
import com.zangetsu101.pass.ui.theme.PassShapes
import com.zangetsu101.pass.ui.theme.PassType

/** The `login | card` toggle in the app bar of the new-entry form. */
@Composable
internal fun EntryTypeToggle(
    type: EntryType,
    enabled: Boolean,
    onSelect: (EntryType) -> Unit,
) {
    Row(
        Modifier
            .clip(PassShapes.extraSmall)
            .border(1.dp, PassColorsDark.Border2, PassShapes.extraSmall),
    ) {
        EntryType.entries.forEach { option ->
            val active = option == type
            Text(
                option.name.lowercase(),
                style =
                    captionSmall.copy(
                        color = if (active) PassColorsDark.Accent else PassColorsDark.TextDim,
                        fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                    ),
                modifier =
                    Modifier
                        .background(if (active) PassColorsDark.AccentDim else Color.Transparent)
                        .selectable(selected = active, enabled = enabled, role = Role.Tab) { onSelect(option) }
                        .padding(horizontal = 9.dp, vertical = 3.dp),
            )
        }
    }
}

/** The warning below the path of a card that is outside a Card Folder. The save is allowed. */
@Composable
internal fun CardFolderWarning(
    enabled: Boolean,
    onAddCardFolder: () -> Unit,
) {
    Row(
        modifier =
            Modifier
                .padding(top = 8.dp)
                .fillMaxWidth()
                .border(1.dp, PassColorsDark.Warning, PassShapes.extraSmall)
                .padding(horizontal = 9.dp, vertical = 7.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            "no cards/ folder · this saves as a login: no card view, no card autofill",
            style = captionSmall.copy(color = PassColorsDark.Warning, lineHeight = 1.5.em),
            modifier = Modifier.weight(1f),
        )
        Text(
            "add cards/",
            style = captionSmall.copy(color = PassColorsDark.Warning, fontWeight = FontWeight.SemiBold),
            modifier =
                Modifier
                    .clip(PassShapes.extraSmall)
                    .border(1.dp, PassColorsDark.Warning, PassShapes.extraSmall)
                    .clickable(enabled = enabled, role = Role.Button, onClick = onAddCardFolder)
                    .padding(horizontal = 7.dp, vertical = 3.dp),
        )
    }
}

@Composable
internal fun CopyAfterSaveRow(
    on: Boolean,
    enabled: Boolean,
    onToggle: () -> Unit,
) {
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .clickable(enabled = enabled, role = Role.Switch, onClick = onToggle)
                .semantics(mergeDescendants = true) {
                    contentDescription = "copy after saving"
                    stateDescription = if (on) "on" else "off"
                }.padding(horizontal = 2.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            buildAnnotatedString {
                append("copy after saving ")
                withStyle(SpanStyle(color = PassColorsDark.TextDim)) { append("-c") }
            },
            style = PassType.Body.copy(fontSize = 11.sp),
            modifier = Modifier.weight(1f),
        )
        PassToggle(on)
    }
}

@Composable
private fun PassToggle(on: Boolean) {
    Box(
        Modifier
            .size(width = 30.dp, height = 16.dp)
            .background(if (on) PassColorsDark.AccentMid else PassColorsDark.Border, CircleShape)
            .border(1.dp, if (on) PassColorsDark.Accent else PassColorsDark.Border2, CircleShape)
            .padding(horizontal = 3.dp),
        contentAlignment = if (on) Alignment.CenterEnd else Alignment.CenterStart,
    ) {
        Box(
            Modifier
                .size(10.dp)
                .background(if (on) PassColorsDark.Accent else PassColorsDark.TextDim, CircleShape),
        )
    }
}

@Composable
internal fun EntryPathField(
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
