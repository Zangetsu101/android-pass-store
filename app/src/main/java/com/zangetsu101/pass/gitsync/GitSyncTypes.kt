// SPDX-License-Identifier: GPL-3.0-or-later
package com.zangetsu101.pass.gitsync

import java.time.Instant

data class FileCommitInfo(
    val commitHash: String,
    val commitTime: Instant,
)

sealed interface SyncOutcome {
    val time: Instant
}

data class SyncResult(
    val newEntries: List<String>,
    val removedEntries: List<String>,
    val pushedCommits: Int,
    override val time: Instant,
) : SyncOutcome

data class UnpushedCommitsDiscarded(
    override val time: Instant,
) : SyncOutcome

data class SyncStatus(
    val lastSyncTime: Instant? = null,
    val localCommit: String? = null,
    val tracked: TrackedBranch? = null,
    val unpushed: List<UnpushedCommit> = emptyList(),
) {
    val isSynced: Boolean get() = localCommit != null && localCommit == tracked?.commit
}

data class TrackedBranch(
    val localName: String,
    val trackingName: String,
    val commit: String,
)

data class UnpushedCommit(
    val changes: List<EntryChange>,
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
    val name: String get() = "git ${operation.name.lowercase()}"

    override fun toString(): String = listOfNotNull(name, target).joinToString(" ")
}

data class SyncState(
    val status: SyncStatus = SyncStatus(),
    val syncing: Boolean = false,
    val command: GitCommand? = null,
    val error: SyncError.SyncFailure? = null,
    val outcome: SyncOutcome? = null,
)

sealed class SyncError : Exception() {
    data class EditRejected(
        override val message: String,
    ) : SyncError()

    data class CloneFailure(
        override val cause: Throwable,
    ) : SyncError() {
        override val message: String get() = "clone failed: ${cause.message}"
    }

    data object DiscardRejected : SyncError()

    sealed class SyncFailure : SyncError()

    data class Conflict(
        val paths: List<String>,
    ) : SyncFailure()

    data class BranchMissing(
        val trackingName: String,
    ) : SyncFailure()

    data class UnrelatedHistories(
        val trackingName: String,
    ) : SyncFailure()

    data class RemoteAhead(
        val command: GitCommand,
    ) : SyncFailure()

    data class CommandFailed(
        val command: GitCommand,
    ) : SyncFailure()

    data object PushRejected : SyncFailure()

    data object WorkingCopyDirty : SyncFailure()

    data object RemoteUnreachable : SyncFailure() {
        override val message: String get() = "could not reach the remote. check your connection and try again."
    }

    data object RemoteNotFound : SyncFailure() {
        override val message: String get() = "remote repository not found. check the url and that your key has access."
    }

    data object AuthFailure : SyncFailure() {
        override val message: String get() = "ssh authentication failed. check that your key has access to the remote."
    }
}
