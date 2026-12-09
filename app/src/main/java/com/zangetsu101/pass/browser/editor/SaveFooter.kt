// SPDX-License-Identifier: GPL-3.0-or-later
package com.zangetsu101.pass.browser.editor

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.dropShadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.shadow.Shadow
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import com.zangetsu101.pass.passstore.EntryType
import com.zangetsu101.pass.ui.theme.PassColorsDark
import com.zangetsu101.pass.ui.theme.PassShapes
import com.zangetsu101.pass.ui.theme.PassType

@Composable
internal fun SaveFooter(
    command: PassCommand,
    lineSummary: String?,
    enabled: Boolean,
    saving: Boolean,
    error: String?,
    onSave: () -> Unit,
    showGlow: Boolean = false,
) {
    val enabledFraction by animateFloatAsState(if (enabled) 1f else 0f, label = "save button")
    val tint = { off: Color, enabledColor: Color -> lerp(off, enabledColor, enabledFraction) }
    HorizontalDivider(color = PassColorsDark.Border, thickness = 1.dp)
    Column(modifier = Modifier.fillMaxWidth().padding(start = 18.dp, end = 18.dp, top = 10.dp, bottom = 12.dp)) {
        error?.let {
            Text(it, style = PassType.Caption.copy(color = PassColorsDark.Danger))
            Spacer(Modifier.height(8.dp))
        }
        Row(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .then(
                        if (showGlow && enabledFraction > 0f) {
                            val glow = PassColorsDark.AccentDim
                            Modifier.dropShadow(
                                PassShapes.small,
                                Shadow(radius = 12.dp, color = glow.copy(alpha = glow.alpha * enabledFraction)),
                            )
                        } else {
                            Modifier
                        },
                    )
                    // AccentDim is see-through, so a lerp to it from the solid Border goes brighter than both. Fade one over the other.
                    .background(PassColorsDark.Border.copy(alpha = 1f - enabledFraction), PassShapes.small)
                    .background(PassColorsDark.AccentDim.copy(alpha = PassColorsDark.AccentDim.alpha * enabledFraction), PassShapes.small)
                    .border(1.dp, tint(PassColorsDark.Border, PassColorsDark.Accent), PassShapes.small)
                    .clip(PassShapes.small)
                    .clickable(enabled = enabled, role = Role.Button, onClick = onSave)
                    // Maestro taps the button by this description. The styled text below has no stable string.
                    .semantics(mergeDescendants = true) { contentDescription = "save entry" }
                    .padding(horizontal = 12.dp, vertical = 10.dp),
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    if (saving) savingText() else commandText(command, tint),
                    style = PassType.Caption.copy(fontWeight = FontWeight.SemiBold),
                )
                val detail = PassType.Caption.copy(color = tint(PassColorsDark.TextFaint, PassColorsDark.TextDim))
                lineSummary?.let { Text(it, style = detail) }
                command.charset?.let { Text("charset  $it", style = detail) }
            }
            Spacer(Modifier.width(8.dp))
            Text(
                "↵",
                style =
                    PassType.Caption.copy(
                        fontWeight = FontWeight.SemiBold,
                        color = tint(PassColorsDark.TextFaint, PassColorsDark.Accent),
                    ),
            )
        }
    }
}

/** The line below the command in the save button. A card counts line 1 too, because a card always has its number. */
internal fun saveLineSummary(
    noteLines: Int,
    type: EntryType,
): String? {
    fun plural(count: Int) = if (count == 1) "" else "s"
    return when {
        type == EntryType.Card -> {
            val details = if (noteLines > 0) " + $noteLines detail${plural(noteLines)}" else ""
            "${noteLines + 1} line${plural(noteLines + 1)} · number$details"
        }

        noteLines > 0 -> {
            "+ $noteLines line${plural(noteLines)} of notes"
        }

        else -> {
            null
        }
    }
}

private fun savingText(): AnnotatedString = AnnotatedString("saving…", SpanStyle(color = PassColorsDark.TextDim))

/** The `pass` command that matches the save, with the flags in the warning color. */
private fun commandText(
    command: PassCommand,
    tint: (off: Color, on: Color) -> Color,
): AnnotatedString {
    val prompt = tint(PassColorsDark.TextFaint, PassColorsDark.TextDim)
    val text = tint(PassColorsDark.TextFaint, PassColorsDark.Accent)
    val flag = tint(PassColorsDark.TextFaint, PassColorsDark.Warning)
    return buildAnnotatedString {
        withStyle(SpanStyle(color = prompt)) { append("> ") }
        command.parts.forEachIndexed { index, part ->
            if (index > 0) append(" ")
            withStyle(SpanStyle(color = if (part.highlighted) flag else text)) { append(part.text) }
        }
    }
}
