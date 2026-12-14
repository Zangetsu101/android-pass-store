// SPDX-License-Identifier: GPL-3.0-or-later
package com.zangetsu101.pass.otp

import com.zangetsu101.pass.passstore.PassEntry
import java.util.Locale

internal fun otpTargetMatches(
    label: OtpLabel,
    entries: List<PassEntry>,
): List<String> {
    val issuer = label.issuer?.let(::slug)?.ifEmpty { null } ?: return emptyList()
    val account = label.account?.lowercase(Locale.ROOT)
    val accountNames = listOfNotNull(account, account?.substringBefore('@'))

    fun firstPart(name: String?) = name?.lowercase(Locale.ROOT)?.substringBefore('.')
    return entries
        .filter { !it.isCard }
        .filter { firstPart(it.domain) == issuer || ('.' in it.username && firstPart(it.username) == issuer) }
        .sortedByDescending {
            it.username.lowercase(Locale.ROOT) in
                accountNames
        }.map { it.path.removeSuffix(".gpg") }
}

/** Replaces the dots in the issuer folder, so that autofill does not read the folder as the domain of a site. */
internal fun defaultOtpPath(label: OtpLabel): String {
    val folder = label.issuer?.let(::slug)?.replace('.', '-')
    val parts = listOfNotNull(folder, label.account?.let(::segment)).filter { it.isNotEmpty() }
    return if (parts.isEmpty()) "" else (listOf("otp") + parts).joinToString("/")
}

private fun slug(text: String) =
    text
        .lowercase(Locale.ROOT)
        .trim()
        .replace(Regex("[^a-z0-9.@_-]+"), "-")
        .trim('-')

private fun segment(text: String) = text.trim().replace(Regex("""[/\\:*?"<>|\p{Cntrl}]"""), "-")
