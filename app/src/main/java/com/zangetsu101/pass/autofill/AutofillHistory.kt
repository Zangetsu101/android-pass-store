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
import java.util.Locale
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
            fillTarget: String,
            legacyFillTarget: String,
            matches: List<PassEntry>,
            indexedEntries: List<PassEntry>,
        ): List<PassEntry> {
            val candidates = matches.filterNot { it.isCard }
            val history = read() ?: return candidates
            val remembered = rememberedLogin(history, fillTarget, legacyFillTarget, candidates, indexedEntries) ?: return candidates
            return listOf(remembered) + candidates.filterNot { it.path == remembered.path }
        }

        /**
         * Returns candidate entries for an OTP form in priority order:
         * 1. The last OTP entry filled on [fillTarget]
         * 2. The last login entry filled on [fillTarget] (for 2-step logins with a Password + OTP entry)
         * 3. Normal domain/package [matches]
         * 4. Matching entries under `otp/<issuer>/...`
         */
        suspend fun suggestOtp(
            fillTarget: String,
            legacyFillTarget: String,
            matches: List<PassEntry>,
            indexedEntries: List<PassEntry>,
            webDomain: String?,
            packageName: String,
        ): List<PassEntry> {
            val domainMatches = matches.filterNot { it.isCard }
            val otpMatches = otpFolderMatches(webDomain, packageName, indexedEntries)
            val history = read()
            val rememberedOtp =
                history
                    ?.get(targetKey(fillTarget, FillKind.Otp))
                    ?.let { path -> indexedEntries.firstOrNull { it.path == path && !it.isCard } }
            val rememberedLogin =
                history?.let { rememberedLogin(it, fillTarget, legacyFillTarget, domainMatches, indexedEntries) }
            return buildList {
                rememberedOtp?.let(::add)
                rememberedLogin?.let(::add)
                addAll(domainMatches)
                addAll(otpMatches)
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
            fillTarget: String,
            legacyFillTarget: String,
            candidates: List<PassEntry>,
            indexedEntries: List<PassEntry>,
        ): PassEntry? {
            val path = history[targetKey(fillTarget, FillKind.Login)]
            return if (path != null) {
                indexedEntries.firstOrNull { it.path == path && !it.isCard }
            } else {
                val legacyPath = history[targetKey(legacyFillTarget, FillKind.Login)]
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

        // Login, card, and OTP fills on one target have separate keys so they do not replace one another.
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

private fun otpFolderMatches(
    webDomain: String?,
    packageName: String,
    indexedEntries: List<PassEntry>,
): List<PassEntry> {
    val otpEntries =
        indexedEntries.mapNotNull { entry ->
            if (entry.isCard || !entry.path.startsWith("otp/", ignoreCase = true) || entry.path.indexOf('/', startIndex = 4) < 0) {
                return@mapNotNull null
            }
            val folder = entry.domain?.takeIf { it.isNotBlank() }?.lowercase(Locale.ROOT) ?: return@mapNotNull null
            entry to folder
        }
    if (otpEntries.isEmpty()) return emptyList()

    val (dashKeys, labelKeys) =
        if (!webDomain.isNullOrBlank()) {
            webDomainOtpKeys(webDomain)
        } else {
            packageOtpKeys(packageName)
        }
    val exact = otpEntries.mapNotNull { (entry, folder) -> if (folder in dashKeys) entry else null }
    val byLabel = otpEntries.mapNotNull { (entry, folder) -> if (folder in labelKeys) entry else null }
    return (exact + byLabel).distinctBy { it.path }
}

private fun webDomainOtpKeys(webDomain: String): Pair<Set<String>, Set<String>> {
    val labels = webDomain.lowercase(Locale.ROOT).split('.').filter { it.isNotEmpty() }
    if (labels.size < 2) return labels.toSet() to emptySet()

    val hasSecondLevelTld =
        labels.size >= 3 && labels.last().length == 2 && labels[labels.size - 2] in SECOND_LEVEL_TLDS
    val tldCount = if (hasSecondLevelTld) 2 else 1
    val dashKeys =
        (0..labels.size - tldCount - 1)
            .map { start -> labels.subList(start, labels.size).joinToString("-") }
            .toSet()
    val labelKeys =
        labels
            .dropLast(tldCount)
            .filterNot { it in GENERIC_HOST_LABELS }
            .toSet()
    return dashKeys to labelKeys
}

private fun packageOtpKeys(packageName: String): Pair<Set<String>, Set<String>> {
    val parts = packageName.lowercase(Locale.ROOT).split('.').filter { it.isNotEmpty() }
    if (parts.size < 2) return emptySet<String>() to emptySet()

    val reversed = parts.asReversed()
    val dashKeys =
        (0..reversed.size - 2)
            .map { start -> reversed.subList(start, reversed.size).joinToString("-") }
            .toSet()
    val labelKeys =
        parts
            .drop(1)
            .filterNot { it in GENERIC_PACKAGE_LABELS }
            .toSet()
    return dashKeys to labelKeys
}

private val SECOND_LEVEL_TLDS = setOf("co", "com", "org", "net", "ac", "gov", "edu")
private val GENERIC_HOST_LABELS =
    setOf("www", "m", "mobile", "login", "signin", "auth", "sso", "id", "account", "accounts", "my", "app", "web", "mail", "secure")
private val GENERIC_PACKAGE_LABELS =
    setOf("android", "mobile", "app", "client", "main", "lite", "pro", "beta", "free", "release", "debug")
