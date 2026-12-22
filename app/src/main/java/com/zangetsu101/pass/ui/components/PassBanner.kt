// SPDX-License-Identifier: GPL-3.0-or-later
package com.zangetsu101.pass.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.zangetsu101.pass.ui.theme.PassColorsDark
import com.zangetsu101.pass.ui.theme.PassShapes
import com.zangetsu101.pass.ui.theme.PassType

@Composable
fun PassBanner(
    borderColor: Color,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    Box(
        modifier =
            modifier
                .fillMaxWidth()
                .background(PassColorsDark.Surface, PassShapes.small)
                .border(1.dp, borderColor, PassShapes.small)
                .padding(horizontal = 10.dp, vertical = 9.dp),
    ) { content() }
}

@Composable
fun PassBannerRow(
    title: String,
    tone: Color,
    sub: String? = null,
    maxLines: Int = 1,
    actions: @Composable () -> Unit,
) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                title,
                style = PassType.Body.copy(color = tone, fontWeight = FontWeight.SemiBold),
                maxLines = maxLines,
                overflow = TextOverflow.Ellipsis,
            )
            if (sub != null) {
                Text(sub, style = PassType.Caption, maxLines = maxLines, overflow = TextOverflow.Ellipsis)
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) { actions() }
    }
}

@Composable
fun PassSmallButton(
    label: String,
    tone: Color,
    ghost: Boolean = false,
    onClick: () -> Unit,
) {
    Text(
        label,
        style = PassType.Caption.copy(color = tone, fontWeight = if (ghost) FontWeight.Normal else FontWeight.SemiBold),
        modifier =
            Modifier
                .background(if (ghost) Color.Transparent else tone.copy(alpha = 0.12f), PassShapes.small)
                .border(1.dp, if (ghost) PassColorsDark.Border2 else tone, PassShapes.small)
                .clickable(onClick = onClick)
                .padding(horizontal = 9.dp, vertical = 4.dp),
    )
}
