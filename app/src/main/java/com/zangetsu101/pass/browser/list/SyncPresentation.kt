// SPDX-License-Identifier: GPL-3.0-or-later
package com.zangetsu101.pass.browser.list

import com.zangetsu101.pass.gitsync.GitCommand
import com.zangetsu101.pass.gitsync.SyncError
import com.zangetsu101.pass.gitsync.SyncOutcome
import com.zangetsu101.pass.gitsync.SyncResult
import com.zangetsu101.pass.gitsync.SyncState
import com.zangetsu101.pass.gitsync.UnpushedCommitsDiscarded
import java.time.Duration
import java.time.Instant

internal enum class SyncTone { ACCENT, DIM, WARNING, DANGER }

internal data class SyncChip(
    val label: String,
    val tone: SyncTone,
    val busy: Boolean = false,
)

internal enum class SyncProblemAction { SHARE_KEY, RETRY, REVIEW }

internal data class SyncProblem(
    val title: String,
    val reason: String?,
    val actions: List<SyncProblemAction>,
)

private data class SyncErrorPresentation(
    val label: String,
    val problem: SyncProblem?,
    val tone: SyncTone = SyncTone.DANGER,
)

internal val OUTCOME_DURATION: Duration = Duration.ofSeconds(4)

internal fun SyncState.recentOutcome(now: Instant): SyncOutcome? = outcome?.takeIf { now < it.time + OUTCOME_DURATION }

internal fun SyncState.chip(
    now: Instant,
    refreshing: Boolean = false,
): SyncChip {
    val recentOutcome = recentOutcome(now)
    val error = error?.presentation()
    val unpushed = status.unpushed.size
    val lastSync = status.lastSyncTime
    return when {
        syncing || refreshing -> SyncChip("syncing…", SyncTone.ACCENT, busy = true)
        command != null -> SyncChip("pushing…", SyncTone.ACCENT, busy = true)
        recentOutcome != null -> SyncChip(recentOutcome.label(), SyncTone.ACCENT)
        error != null -> SyncChip(if (unpushed > 0) "${error.label} · ↑$unpushed" else error.label, error.tone)
        unpushed > 0 -> SyncChip("↑$unpushed unpushed", SyncTone.DIM)
        status.isSynced -> SyncChip(if (lastSync == null) "synced" else "synced · ${syncAge(lastSync, now)}", SyncTone.ACCENT)
        else -> SyncChip("sync", SyncTone.DIM)
    }
}

private fun SyncOutcome.label(): String =
    when (this) {
        is UnpushedCommitsDiscarded -> {
            "✓ discarded"
        }

        is SyncResult -> {
            val changed = newEntries.size + removedEntries.size
            when {
                changed > 0 && pushedCommits > 0 -> "✓ $changed changed · ↑$pushedCommits"
                changed > 0 -> "✓ $changed changed"
                pushedCommits > 0 -> "✓ $pushedCommits pushed"
                else -> "✓ up to date"
            }
        }
    }

internal fun SyncError.SyncFailure.problem(): SyncProblem? = presentation().problem

private fun SyncError.SyncFailure.presentation(): SyncErrorPresentation {
    fun access(
        title: String,
        reason: String,
    ) = SyncErrorPresentation("no access", SyncProblem(title, reason, listOf(SyncProblemAction.SHARE_KEY, SyncProblemAction.RETRY)))

    fun failed(
        title: String,
        reason: String?,
    ) = SyncErrorPresentation("sync failed", SyncProblem(title, reason, listOf(SyncProblemAction.RETRY)))

    fun failed(command: GitCommand) = failed("${command.name} failed", command.target)

    return when (this) {
        SyncError.RemoteUnreachable -> {
            SyncErrorPresentation("offline", problem = null, SyncTone.WARNING)
        }

        is SyncError.Conflict -> {
            val reason = "${entriesLabel()} changed on both branches"
            SyncErrorPresentation("conflict", SyncProblem("rebase conflict", reason, listOf(SyncProblemAction.REVIEW)))
        }

        SyncError.PushRejected -> {
            access("push rejected", "your ssh key has no write access")
        }

        SyncError.AuthFailure -> {
            access("ssh authentication failed", "github refused your public key")
        }

        SyncError.RemoteNotFound -> {
            access("remote not found", "wrong url, or no access for your key")
        }

        is SyncError.BranchMissing -> {
            failed("upstream gone", "$trackingName does not exist")
        }

        is SyncError.UnrelatedHistories -> {
            failed("unrelated histories", "$trackingName has no common commit")
        }

        SyncError.WorkingCopyDirty -> {
            failed("dirty working tree", "uncommitted changes in the store")
        }

        is SyncError.CommandFailed -> {
            failed(command)
        }

        is SyncError.RemoteAhead -> {
            failed(command)
        }
    }
}

internal fun SyncError.Conflict.entriesLabel(): String = paths.singleOrNull() ?: "${paths.size} entries"

internal fun commitCountLabel(count: Int): String = if (count == 1) "1 commit" else "$count commits"

private fun syncAge(
    lastSync: Instant,
    now: Instant,
): String {
    val minutes = Duration.between(lastSync, now).toMinutes()
    return when {
        minutes < 1 -> "just now"
        minutes < 60 -> "${minutes}m ago"
        minutes < 1440 -> "${minutes / 60}h ago"
        else -> "${minutes / 1440}d ago"
    }
}
