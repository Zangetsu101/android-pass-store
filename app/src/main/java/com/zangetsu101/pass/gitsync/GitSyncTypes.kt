// SPDX-License-Identifier: GPL-3.0-or-later
package com.zangetsu101.pass.gitsync

import java.time.Instant

data class FileCommitInfo(
    val commitHash: String,
    val commitTime: Instant,
)

data class SyncResult(
    val newEntries: List<String>,
    val removedEntries: List<String>,
    val pushedCommits: Int,
    val lastSyncTime: Instant,
)

data class SyncStatus(
    val lastSyncTime: Instant? = null,
    val localCommit: String? = null,
    val upstreamCommit: String? = null,
    val unpushed: List<UnpushedCommit> = emptyList(),
    val discardPaths: List<EntryChange> = emptyList(),
) {
    val isSynced: Boolean get() = localCommit != null && localCommit == upstreamCommit
}

data class UnpushedCommit(
    val message: String,
    val paths: List<String>,
)

data class EntryChange(
    val path: String,
    val action: EntryChangeAction,
)

enum class EntryChangeAction {
    ADDED,
    DELETED,
    EDITED,
}

enum class GitOperation { FETCH, REBASE, PUSH }

data class GitCommand(
    val operation: GitOperation,
    val target: String? = null,
) {
    override fun toString(): String = listOfNotNull("git", operation.name.lowercase(), target).joinToString(" ")
}

data class SyncState(
    val status: SyncStatus = SyncStatus(),
    val command: GitCommand? = null,
    val error: SyncError? = null,
    val result: SyncResult? = null,
)

sealed class SyncError : Exception() {
    data class EditRejected(
        override val message: String,
    ) : SyncError()

    data class Conflict(
        val paths: List<String>,
    ) : SyncError() {
        override val message: String get() = "sync conflict · ${paths.joinToString()}"
    }

    data class PushRejected(
        override val message: String = "the remote rejected the push. check that your ssh key has write access and try again.",
    ) : SyncError()

    data class BranchMissing(
        val trackingName: String,
    ) : SyncError() {
        override val message: String get() = "the tracked branch is missing. check the remote branch."
    }

    data class UnrelatedHistories(
        val trackingName: String,
    ) : SyncError() {
        override val message: String get() = "the remote replaced its history. check the remote branch before syncing."
    }

    data class RemoteAhead(
        val command: GitCommand,
    ) : SyncError() {
        override val message: String get() = "the remote has new commits. sync before you push."
    }

    data class WorkingCopyDirty(
        override val message: String = "the working copy has unfinished changes. resolve them before syncing.",
    ) : SyncError()

    data class CommandFailed(
        val command: GitCommand,
    ) : SyncError() {
        override val message: String get() = "$command failed. try syncing again."
    }

    data class DiscardRejected(
        override val message: String = "the working copy changed. return home and sync again before discarding.",
    ) : SyncError()

    data class RemoteUnreachable(
        override val message: String = "could not reach the remote. check your connection and try again.",
    ) : SyncError()

    data class RemoteNotFound(
        override val message: String = "remote repository not found. check the url and that your key has access.",
    ) : SyncError()

    data class AuthFailure(
        override val message: String = "ssh authentication failed. check that your key has access to the remote.",
    ) : SyncError()

    data class CloneFailure(
        override val cause: Throwable,
    ) : SyncError() {
        override val message: String get() = "clone failed: ${cause.message}"
    }
}
