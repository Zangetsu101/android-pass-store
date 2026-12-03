// SPDX-License-Identifier: GPL-3.0-or-later
package com.zangetsu101.pass.otp

import com.zangetsu101.pass.passstore.PassEntry
import java.util.Locale

/**
 * The entries that can take the otp of [label], best match first, as paths without `.gpg`.
 * The issuer slug must equal the first part of the domain (`github` → `github.com/alice`).
 * It can also equal the first part of a file name with a site in it (`proton` → `mail/proton.me`).
 * An entry whose name is the account ranks first. Cards never match.
 */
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

/**
 * The path that a new OTP-only Entry gets: `otp/<issuer slug>/<account>`. A missing part is left out.
 * The folder gets no dot, so autofill does not read it as the domain of a site.
 */
internal fun defaultOtpPath(label: OtpLabel): String {
    val folder = label.issuer?.let(::slug)?.replace('.', '-')
    val parts = listOfNotNull(folder, label.account?.let(::segment)).filter { it.isNotEmpty() }
    return if (parts.isEmpty()) "" else (listOf("otp") + parts).joinToString("/")
}

/** A lowercase slug, such as `amazon-web-services` for `Amazon Web Services`. */
private fun slug(text: String) =
    text
        .lowercase(Locale.ROOT)
        .trim()
        .replace(Regex("[^a-z0-9.@_-]+"), "-")
        .trim('-')

/** [text] as one path segment: the characters that a path cannot hold become `-`. */
private fun segment(text: String) = text.trim().replace(Regex("""[/\\:*?"<>|\p{Cntrl}]"""), "-")
