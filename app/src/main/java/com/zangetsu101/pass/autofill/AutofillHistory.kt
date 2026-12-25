// SPDX-License-Identifier: GPL-3.0-or-later
package com.zangetsu101.pass.autofill

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import com.zangetsu101.pass.passstore.PassEntry
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import javax.inject.Inject
import javax.inject.Qualifier
import javax.inject.Singleton

@Qualifier
@Retention(AnnotationRetention.BINARY)
annotation class AutofillHistoryStore

/**
 * Remembers the entry that the user filled last on each fill target.
 * A fill target is the web domain of a browser form, or the package name of a native app.
 *
 * The history holds entry paths only. A fill must work even if the store fails.
 */
@Singleton
class AutofillHistory
    @Inject
    constructor(
        @AutofillHistoryStore private val store: DataStore<Preferences>,
    ) {
        suspend fun record(
            fillTarget: String,
            entry: PassEntry,
            kind: FillKind = if (entry.isCard) FillKind.Card else FillKind.Login,
        ) {
            try {
                store.edit {
                    it[targetKey(fillTarget, kind)] = entry.path
                    if (kind == FillKind.Card) it[KEY_LAST_CARD] = entry.path
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
            }
        }

        suspend fun suggestLogins(
            target: FillTarget,
            matches: List<PassEntry>,
            indexedEntries: List<PassEntry>,
        ): List<PassEntry> {
            val candidates = matches.filterNot { it.isCard }
            val history = read() ?: return candidates
            val remembered = rememberedLogin(history, target, candidates, indexedEntries) ?: return candidates
            return listOf(remembered) + candidates.filterNot { it.path == remembered.path }
        }

        suspend fun suggestOtp(
            target: FillTarget,
            matches: List<PassEntry>,
            otpFolderMatches: List<PassEntry>,
            indexedEntries: List<PassEntry>,
        ): List<PassEntry> {
            val domainMatches = matches.filterNot { it.isCard }
            val folderMatches = otpFolderMatches.filterNot { it.isCard }
            val history = read()
            val rememberedOtp =
                history
                    ?.get(targetKey(target.storageKey, FillKind.Otp))
                    ?.let { path -> indexedEntries.firstOrNull { it.path == path && !it.isCard } }
            val rememberedLogin = history?.let { rememberedLogin(it, target, domainMatches, indexedEntries) }
            return buildList {
                rememberedOtp?.let(::add)
                rememberedLogin?.let(::add)
                addAll(domainMatches)
                addAll(folderMatches)
            }.distinctBy { it.path }
        }

        /**
         * Sorts [candidates] for [fillTarget]. The entry that was filled last on the target comes first.
         * The card that was filled last on any target comes second. The other entries keep their order.
         */
        suspend fun rank(
            fillTarget: String,
            candidates: List<PassEntry>,
        ): List<PassEntry> {
            val history = read() ?: return candidates
            val lastCard = history[KEY_LAST_CARD]
            return candidates.sortedBy {
                val kind = if (it.isCard) FillKind.Card else FillKind.Login
                when (it.path) {
                    history[targetKey(fillTarget, kind)] -> 0
                    lastCard -> 1
                    else -> 2
                }
            }
        }

        private fun rememberedLogin(
            history: Preferences,
            target: FillTarget,
            candidates: List<PassEntry>,
            indexedEntries: List<PassEntry>,
        ): PassEntry? {
            val path = history[targetKey(target.storageKey, FillKind.Login)]
            return if (path != null) {
                indexedEntries.firstOrNull { it.path == path && !it.isCard }
            } else {
                val legacyPath = history[targetKey(target.name, FillKind.Login)]
                candidates.firstOrNull { it.path == legacyPath }
            }
        }

        private suspend fun read(): Preferences? =
            try {
                withTimeoutOrNull(READ_TIMEOUT_MS) { store.data.first() }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            }

        suspend fun clear() {
            store.edit { it.clear() }
        }

        private fun targetKey(
            fillTarget: String,
            kind: FillKind,
        ): Preferences.Key<String> {
            val prefix =
                when (kind) {
                    FillKind.Login -> "login"
                    FillKind.Card -> "card"
                    FillKind.Otp -> "otp"
                }
            return stringPreferencesKey("$prefix:$fillTarget")
        }

        private companion object {
            val KEY_LAST_CARD = stringPreferencesKey("last_card")

            // The system waits only a short time for the answer to a fill request.
            const val READ_TIMEOUT_MS = 1_000L
        }
    }
