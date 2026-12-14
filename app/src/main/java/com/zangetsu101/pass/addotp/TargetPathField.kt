// SPDX-License-Identifier: GPL-3.0-or-later
package com.zangetsu101.pass.addotp

import com.zangetsu101.pass.browser.create.EntryPathOptions
import com.zangetsu101.pass.browser.create.PathStatus
import com.zangetsu101.pass.browser.create.PathSuggestion
import com.zangetsu101.pass.browser.create.PathTone
import com.zangetsu101.pass.passstore.EntryPath

internal class TargetPathField(
    val status: PathStatus,
    val tag: String?,
    val suggestions: List<PathSuggestion>,
)

/** A path that names an entry gets no fuzzy suggestions, but it can still get the other matches of the link. */
internal fun targetPathField(
    form: AddOtpUiState.Form,
    options: EntryPathOptions,
): TargetPathField {
    val suggestions =
        when {
            form.otherMatches.isNotEmpty() -> form.otherMatches.map { PathSuggestion(it, folder = false, match = 0 until 0) }
            form.target is OtpTarget.Existing -> emptyList()
            else -> options.suggestions(EntryPath(form.path))
        }

    fun hint(text: String) = PathStatus(text.takeIf { suggestions.isEmpty() })
    return when (val target = form.target) {
        is OtpTarget.Invalid -> TargetPathField(PathStatus(target.message, PathTone.Error), null, suggestions)
        is OtpTarget.Existing -> TargetPathField(hint("adds the otp to this entry"), "exists", suggestions)
        OtpTarget.New -> TargetPathField(hint("new otp-only entry"), "new", suggestions)
        OtpTarget.Empty -> TargetPathField(PathStatus(null), null, suggestions)
    }
}
