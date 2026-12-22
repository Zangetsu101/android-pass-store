// SPDX-License-Identifier: GPL-3.0-or-later
package com.zangetsu101.pass.browser.list

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.zangetsu101.pass.gitsync.EntryChange
import com.zangetsu101.pass.gitsync.EntryChangeAction
import com.zangetsu101.pass.ui.components.PassBottomSheet
import com.zangetsu101.pass.ui.components.PassSecondaryButton
import com.zangetsu101.pass.ui.components.PassTag
import com.zangetsu101.pass.ui.theme.PassColorsDark
import com.zangetsu101.pass.ui.theme.PassType

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ConflictSheet(
    review: ConflictReview,
    viewModel: EntryBrowserViewModel,
) {
    val unpushed = review.reviewedStatus.unpushed
    val commitCount = commitCountLabel(unpushed.size)
    val discarding = review.step == ConflictReviewStep.DISCARDING
    PassBottomSheet(onDismissRequest = viewModel::closeReview, dismissible = !discarding) {
        Column(
            modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 20.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("rebase conflict", style = PassType.Body.copy(color = PassColorsDark.Danger, fontWeight = FontWeight.SemiBold))
                Text(
                    "${review.conflict.entriesLabel()} changed on ${review.tracked.localName} and on ${review.tracked.trackingName}.",
                    style = PassType.Body,
                )
            }
            Text("unpushed commits (${unpushed.size})", style = PassType.Label.copy(color = PassColorsDark.TextDim))
            LazyColumn(modifier = Modifier.weight(1f, fill = false), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                items(unpushed.flatMap { it.changes }) { change ->
                    ChangeRow(change, inConflict = change.path in review.conflict.paths)
                }
            }
            if (review.step == ConflictReviewStep.FAILED) {
                Text(
                    "could not discard. sync again, then try again.",
                    style = PassType.Body.copy(color = PassColorsDark.Danger),
                )
            }
            when (review.step) {
                ConflictReviewStep.LIST, ConflictReviewStep.FAILED -> {
                    Text("to use ${review.tracked.trackingName}, discard your unpushed commits.", style = PassType.Body)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        PassSecondaryButton(viewModel::closeReview, "not now", Modifier.weight(1f))
                        PassSecondaryButton(viewModel::askToDiscard, "discard $commitCount", Modifier.weight(1f), danger = true)
                    }
                }

                ConflictReviewStep.CONFIRM, ConflictReviewStep.DISCARDING -> {
                    val all = if (unpushed.size == 1) "" else "all "
                    Text("you lose $all$commitCount. you cannot undo this.", style = PassType.Body)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        PassSecondaryButton(
                            onClick = viewModel::discardUnpushed,
                            label = if (discarding) "discarding…" else "yes, discard",
                            modifier = Modifier.weight(1f),
                            enabled = !discarding,
                            danger = true,
                        )
                        PassSecondaryButton(viewModel::keepUnpushed, "keep", Modifier.weight(1f), enabled = !discarding)
                    }
                }
            }
        }
    }
}

@Composable
private fun ChangeRow(
    change: EntryChange,
    inConflict: Boolean,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(change.path, style = PassType.Body, modifier = Modifier.weight(1f))
        if (inConflict) PassTag("conflict", tone = PassColorsDark.Danger)
        Text(
            when (change.action) {
                EntryChangeAction.ADDED -> "added"
                EntryChangeAction.DELETED -> "deleted"
                EntryChangeAction.EDITED -> "edited"
            },
            style = PassType.Caption,
        )
    }
}
