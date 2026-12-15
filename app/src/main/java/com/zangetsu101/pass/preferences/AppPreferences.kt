// SPDX-License-Identifier: GPL-3.0-or-later
package com.zangetsu101.pass.preferences

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class AppPreferences
    @Inject
    constructor(
        private val store: DataStore<Preferences>,
    ) {
        // empty string = not configured (onboarding needed); non-empty = configured
        val remoteUrl: Flow<String> = store.data.map { it[KEY_REMOTE_URL] ?: "" }
        val sessionTimeoutMinutes: Flow<Int> = store.data.map { it[KEY_SESSION_TIMEOUT] ?: 5 }
        val sshPublicKey: Flow<String?> = store.data.map { it[KEY_SSH_PUBLIC_KEY] }
        val sshKeySource: Flow<String?> = store.data.map { it[KEY_SSH_KEY_SOURCE] }
        val gpgImported: Flow<Boolean> = store.data.map { it[KEY_GPG_IMPORTED] ?: false }
        val clipboardTimeoutSeconds: Flow<Int> = store.data.map { it[KEY_CLIPBOARD_TIMEOUT] ?: 45 }
        val defaultViewTree: Flow<Boolean> = store.data.map { it[KEY_DEFAULT_VIEW_TREE] ?: true }
        val sessionLastTouched: Flow<Long> = store.data.map { it[KEY_SESSION_LAST_TOUCHED] ?: -1L }

        /** The label of the update channel. Null means that the user did not choose one. */
        val updateChannel: Flow<String?> = store.data.map { it[KEY_UPDATE_CHANNEL] }

        /** The time of the last update check that succeeded, or 0 if no check succeeded. */
        val lastUpdateCheckEpochMs: Flow<Long> = store.data.map { it[KEY_LAST_UPDATE_CHECK] ?: 0L }

        /** The versionCode of the update banner that the user dismissed, or 0. */
        val dismissedUpdateVersionCode: Flow<Long> = store.data.map { it[KEY_DISMISSED_UPDATE] ?: 0L }

        /** The release that the last update check found, as JSON. Null when no update is known. */
        val knownUpdateJson: Flow<String?> = store.data.map { it[KEY_KNOWN_UPDATE] }

        /** The time of the last clone, sync, or push, in epoch milliseconds. Null when never synced. */
        val lastSyncEpochMs: Flow<Long?> = store.data.map { it[KEY_LAST_SYNC] }

        suspend fun setRemoteUrl(url: String) = store.edit { it[KEY_REMOTE_URL] = url }

        suspend fun clearRemoteUrl() = store.edit { it.remove(KEY_REMOTE_URL) }

        suspend fun setSessionTimeout(minutes: Int) = store.edit { it[KEY_SESSION_TIMEOUT] = minutes }

        suspend fun setSshPublicKey(key: String) = store.edit { it[KEY_SSH_PUBLIC_KEY] = key }

        suspend fun setSshKeySource(source: String) = store.edit { it[KEY_SSH_KEY_SOURCE] = source }

        suspend fun setGpgImported(done: Boolean) = store.edit { it[KEY_GPG_IMPORTED] = done }

        suspend fun setClipboardTimeout(seconds: Int) = store.edit { it[KEY_CLIPBOARD_TIMEOUT] = seconds }

        suspend fun setDefaultViewTree(tree: Boolean) = store.edit { it[KEY_DEFAULT_VIEW_TREE] = tree }

        suspend fun setSessionLastTouched(timestamp: Long) = store.edit { it[KEY_SESSION_LAST_TOUCHED] = timestamp }

        suspend fun setUpdateChannel(label: String) =
            store.edit {
                it[KEY_UPDATE_CHANNEL] = label
                // The result of the last check belongs to the old channel.
                it.remove(KEY_KNOWN_UPDATE)
                it.remove(KEY_LAST_UPDATE_CHECK)
            }

        /** Records an update check that succeeded. [releaseJson] is null when no update is available. */
        suspend fun setUpdateCheckResult(
            epochMs: Long,
            releaseJson: String?,
        ) = store.edit {
            it[KEY_LAST_UPDATE_CHECK] = epochMs
            if (releaseJson == null) it.remove(KEY_KNOWN_UPDATE) else it[KEY_KNOWN_UPDATE] = releaseJson
        }

        suspend fun setDismissedUpdateVersionCode(versionCode: Long) = store.edit { it[KEY_DISMISSED_UPDATE] = versionCode }

        suspend fun setLastSyncEpochMs(epochMs: Long) = store.edit { it[KEY_LAST_SYNC] = epochMs }

        suspend fun clearAll() = store.edit { it.clear() }

        companion object {
            private val KEY_REMOTE_URL = stringPreferencesKey("remote_url")
            private val KEY_SESSION_TIMEOUT = intPreferencesKey("session_timeout_minutes")
            private val KEY_SSH_PUBLIC_KEY = stringPreferencesKey("ssh_public_key")
            private val KEY_GPG_IMPORTED = booleanPreferencesKey("gpg_imported")
            private val KEY_SSH_KEY_SOURCE = stringPreferencesKey("ssh_key_source")
            private val KEY_CLIPBOARD_TIMEOUT = intPreferencesKey("clipboard_timeout_seconds")
            private val KEY_DEFAULT_VIEW_TREE = booleanPreferencesKey("default_view_tree")
            private val KEY_SESSION_LAST_TOUCHED = longPreferencesKey("session_last_touched")
            private val KEY_UPDATE_CHANNEL = stringPreferencesKey("update_channel")
            private val KEY_LAST_UPDATE_CHECK = longPreferencesKey("last_update_check_epoch_ms")
            private val KEY_DISMISSED_UPDATE = longPreferencesKey("dismissed_update_version_code")
            private val KEY_KNOWN_UPDATE = stringPreferencesKey("known_update_release")
            private val KEY_LAST_SYNC = longPreferencesKey("last_sync_epoch_ms")
        }
    }
