// SPDX-License-Identifier: GPL-3.0-or-later
package com.zangetsu101.pass.browser.list

import com.zangetsu101.pass.gitsync.EntryChange
import com.zangetsu101.pass.gitsync.EntryChangeAction
import com.zangetsu101.pass.gitsync.GitCommand
import com.zangetsu101.pass.gitsync.GitOperation
import com.zangetsu101.pass.gitsync.SyncError
import com.zangetsu101.pass.gitsync.SyncResult
import com.zangetsu101.pass.gitsync.SyncState
import com.zangetsu101.pass.gitsync.SyncStatus
import com.zangetsu101.pass.gitsync.TrackedBranch
import com.zangetsu101.pass.gitsync.UnpushedCommit
import com.zangetsu101.pass.gitsync.UnpushedCommitsDiscarded
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.Arguments.arguments
import org.junit.jupiter.params.provider.MethodSource
import java.time.Instant

internal class SyncPresentationTest {
    @ParameterizedTest(name = "{0}")
    @MethodSource("chips")
    fun `the chip shows the state of the sync`(
        label: String,
        tone: SyncTone,
        state: SyncState,
    ) {
        val chip = state.chip(NOW)

        assertEquals(label, chip.label)
        assertEquals(tone, chip.tone)
    }

    @Test
    fun `the chip shows a result for 4 seconds`() {
        val synced = SyncState(status = SYNCED, outcome = SyncResult(listOf("a.gpg"), emptyList(), pushedCommits = 0, NOW))

        assertEquals("✓ 1 changed", synced.chip(NOW.plusMillis(3_999)).label)
        assertEquals("synced · just now", synced.chip(NOW.plusMillis(4_000)).label)
    }

    @Test
    fun `the chip is busy while a sync or a push runs`() {
        assertEquals(SyncChip("syncing…", SyncTone.ACCENT, busy = true), SyncState(syncing = true, command = PUSH).chip(NOW))
        assertEquals(SyncChip("pushing…", SyncTone.ACCENT, busy = true), SyncState(command = PUSH).chip(NOW))
        assertEquals(SyncChip("syncing…", SyncTone.ACCENT, busy = true), SyncState(status = SYNCED).chip(NOW, refreshing = true))
        assertEquals(SyncChip("synced · just now", SyncTone.ACCENT, busy = false), SyncState(status = SYNCED).chip(NOW))
    }

    @ParameterizedTest(name = "{1}")
    @MethodSource("problems")
    fun `the box shows the title, the reason and the actions of a failure`(
        error: SyncError.SyncFailure,
        title: String,
        reason: String,
        actions: List<SyncProblemAction>,
    ) {
        assertEquals(SyncProblem(title, reason, actions), error.problem())
    }

    @Test
    fun `an unreachable remote has no box`() {
        assertEquals(null, SyncError.RemoteUnreachable.problem())
    }

    private companion object {
        val NOW: Instant = Instant.parse("2026-01-02T03:04:05Z")
        val SYNCED = SyncStatus(lastSyncTime = NOW, localCommit = "a", tracked = TrackedBranch("main", "origin/main", "a"))
        val EDIT = UnpushedCommit(listOf(EntryChange("github.com/alice", EntryChangeAction.EDITED)))
        val AHEAD = SyncStatus(lastSyncTime = NOW, localCommit = "b", tracked = SYNCED.tracked, unpushed = listOf(EDIT, EDIT))
        val PUSH = GitCommand(GitOperation.PUSH, "origin")

        private fun result(
            new: Int,
            removed: Int,
            pushed: Int,
        ) = SyncState(status = SYNCED, outcome = SyncResult(List(new) { "new$it.gpg" }, List(removed) { "old$it.gpg" }, pushed, NOW))

        private fun syncedAgo(minutes: Long) = SyncState(status = SYNCED.copy(lastSyncTime = NOW.minusSeconds(minutes * 60)))

        @JvmStatic
        fun chips(): List<Arguments> =
            listOf(
                arguments("sync", SyncTone.DIM, SyncState()),
                arguments("✓ up to date", SyncTone.ACCENT, result(new = 0, removed = 0, pushed = 0)),
                arguments("✓ 4 changed", SyncTone.ACCENT, result(new = 3, removed = 1, pushed = 0)),
                arguments("✓ 1 pushed", SyncTone.ACCENT, result(new = 0, removed = 0, pushed = 1)),
                arguments("✓ 2 changed · ↑1", SyncTone.ACCENT, result(new = 2, removed = 0, pushed = 1)),
                arguments("✓ discarded", SyncTone.ACCENT, SyncState(status = SYNCED, outcome = UnpushedCommitsDiscarded(NOW))),
                arguments("offline", SyncTone.WARNING, SyncState(status = SYNCED, error = SyncError.RemoteUnreachable)),
                arguments("offline · ↑2", SyncTone.WARNING, SyncState(status = AHEAD, error = SyncError.RemoteUnreachable)),
                arguments("no access · ↑2", SyncTone.DANGER, SyncState(status = AHEAD, error = SyncError.PushRejected)),
                arguments("no access", SyncTone.DANGER, SyncState(status = SYNCED, error = SyncError.AuthFailure)),
                arguments("no access", SyncTone.DANGER, SyncState(status = SYNCED, error = SyncError.RemoteNotFound)),
                arguments(
                    "conflict · ↑2",
                    SyncTone.DANGER,
                    SyncState(status = AHEAD, error = SyncError.Conflict(listOf("github.com/alice"))),
                ),
                arguments("sync failed", SyncTone.DANGER, SyncState(status = SYNCED, error = SyncError.CommandFailed(PUSH))),
                arguments("↑2 unpushed", SyncTone.DIM, SyncState(status = AHEAD)),
                arguments("synced", SyncTone.ACCENT, SyncState(status = SYNCED.copy(lastSyncTime = null))),
                arguments("synced · 1m ago", SyncTone.ACCENT, syncedAgo(minutes = 1)),
                arguments("synced · 59m ago", SyncTone.ACCENT, syncedAgo(minutes = 59)),
                arguments("synced · 1h ago", SyncTone.ACCENT, syncedAgo(minutes = 60)),
                arguments("synced · 23h ago", SyncTone.ACCENT, syncedAgo(minutes = 1439)),
                arguments("synced · 1d ago", SyncTone.ACCENT, syncedAgo(minutes = 1440)),
                arguments("sync", SyncTone.DIM, SyncState(status = AHEAD.copy(unpushed = emptyList()))),
            )

        @JvmStatic
        fun problems(): List<Arguments> {
            val retry = listOf(SyncProblemAction.RETRY)
            val access = listOf(SyncProblemAction.SHARE_KEY, SyncProblemAction.RETRY)
            val review = listOf(SyncProblemAction.REVIEW)
            return listOf(
                arguments(SyncError.PushRejected, "push rejected", "your ssh key has no write access", access),
                arguments(SyncError.AuthFailure, "ssh authentication failed", "github refused your public key", access),
                arguments(SyncError.RemoteNotFound, "remote not found", "wrong url, or no access for your key", access),
                arguments(
                    SyncError.Conflict(listOf("github.com/alice")),
                    "rebase conflict",
                    "github.com/alice changed on both branches",
                    review,
                ),
                arguments(SyncError.Conflict(listOf("a", "b")), "rebase conflict", "2 entries changed on both branches", review),
                arguments(SyncError.BranchMissing("origin/main"), "upstream gone", "origin/main does not exist", retry),
                arguments(SyncError.UnrelatedHistories("origin/main"), "unrelated histories", "origin/main has no common commit", retry),
                arguments(SyncError.WorkingCopyDirty, "dirty working tree", "uncommitted changes in the store", retry),
                arguments(
                    SyncError.CommandFailed(GitCommand(GitOperation.REBASE, "origin/main")),
                    "git rebase failed",
                    "origin/main",
                    retry,
                ),
                arguments(SyncError.RemoteAhead(PUSH), "git push failed", "origin", retry),
            )
        }
    }
}
