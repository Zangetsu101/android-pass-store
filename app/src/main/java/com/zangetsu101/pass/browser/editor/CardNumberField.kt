// SPDX-License-Identifier: GPL-3.0-or-later
package com.zangetsu101.pass.browser.editor

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.dropShadow
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.shadow.Shadow
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.OffsetMapping
import androidx.compose.ui.text.input.TransformedText
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import com.zangetsu101.pass.passstore.cardChecksumFails
import com.zangetsu101.pass.passstore.cardNumberDigits
import com.zangetsu101.pass.passstore.cardNumberStatus
import com.zangetsu101.pass.passstore.groupCardNumber
import com.zangetsu101.pass.passstore.isCardNumber
import com.zangetsu101.pass.ui.theme.PassColorsDark
import com.zangetsu101.pass.ui.theme.PassShapes
import com.zangetsu101.pass.ui.theme.PassType

private val numberStyle = PassType.Body.copy(fontSize = 15.sp, letterSpacing = 0.06.em)

/** Line 1 of a Card Entry. The field shows a [number] in groups, and other text on line 1 as it is written. */
@Composable
internal fun CardNumberField(
    number: String,
    enabled: Boolean,
    onChange: (String) -> Unit,
) {
    Row(verticalAlignment = Alignment.Bottom) {
        Text("card number", style = PassType.Label, modifier = Modifier.weight(1f))
        Text("line 1 · in place of password", style = captionSmall)
    }
    Spacer(Modifier.height(6.dp))
    BasicTextField(
        value = number,
        onValueChange = onChange,
        enabled = enabled,
        singleLine = true,
        textStyle = numberStyle,
        cursorBrush = SolidColor(PassColorsDark.Accent),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, autoCorrectEnabled = false),
        visualTransformation = CardNumberGroups,
        modifier =
            Modifier
                .fillMaxWidth()
                .dropShadow(PassShapes.small, Shadow(radius = 20.dp, color = PassColorsDark.AccentDim))
                .background(PassColorsDark.Surface, PassShapes.small)
                .border(1.dp, PassColorsDark.Accent.copy(alpha = 0.33f), PassShapes.small)
                .padding(horizontal = 12.dp, vertical = 14.dp)
                .semantics { contentDescription = "edit card number" },
        decorationBox = { field ->
            Box {
                if (number.isEmpty()) {
                    Text(
                        "0000 0000 0000 0000",
                        style = numberStyle.copy(color = PassColorsDark.TextFaint),
                    )
                }
                field()
            }
        },
    )
    Spacer(Modifier.height(6.dp))
    val digits = cardNumberDigits(number)
    Text(
        cardNumberStatus(digits),
        style = captionSmall.copy(color = if (cardChecksumFails(digits)) PassColorsDark.Warning else PassColorsDark.TextDim),
    )
}

private object CardNumberGroups : VisualTransformation {
    override fun filter(text: AnnotatedString): TransformedText {
        if (!isCardNumber(text.text)) return TransformedText(text, OffsetMapping.Identity)
        val grouped = groupCardNumber(text.text)
        val mapping =
            object : OffsetMapping {
                override fun originalToTransformed(offset: Int): Int {
                    if (offset == 0) return 0
                    var digits = 0
                    grouped.forEachIndexed { index, char ->
                        if (char != ' ' && ++digits == offset) return index + 1
                    }
                    return grouped.length
                }

                override fun transformedToOriginal(offset: Int) = grouped.take(offset).count { it != ' ' }
            }
        return TransformedText(AnnotatedString(grouped), mapping)
    }
}
