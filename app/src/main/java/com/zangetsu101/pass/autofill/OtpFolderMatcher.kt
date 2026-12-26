// SPDX-License-Identifier: GPL-3.0-or-later
package com.zangetsu101.pass.autofill

import com.zangetsu101.pass.passstore.PassEntry
import java.util.Locale

internal fun otpFolderMatches(
    target: FillTarget,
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
        when (target) {
            is FillTarget.Web -> webDomainOtpKeys(target.domain)
            is FillTarget.App -> packageOtpKeys(target.packageName)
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
