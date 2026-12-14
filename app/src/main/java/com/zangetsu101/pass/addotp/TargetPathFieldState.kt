// SPDX-License-Identifier: GPL-3.0-or-later
package com.zangetsu101.pass.addotp

import com.zangetsu101.pass.browser.create.EntryPathOptions
import com.zangetsu101.pass.browser.create.PathStatus
import com.zangetsu101.pass.browser.create.PathSuggestion
import com.zangetsu101.pass.browser.create.PathTone
import com.zangetsu101.pass.passstore.EntryPath

internal class TargetPathFieldState(
    val status: PathStatus,
    val tag: String?,
    val suggestions: List<PathSuggestion>,
)

internal fun targetPathField(
    form: AddOtpUiState.Form,
    options: EntryPathOptions,
): TargetPathFieldState {
    val matches = form.otherMatches.map { PathSuggestion(it, folder = false, match = 0 until 0) }
    val suggestions by lazy { matches.ifEmpty { options.suggestions(EntryPath(form.path)) } }

    fun hint(
        text: String,
        shown: List<PathSuggestion>,
    ) = PathStatus(text.takeIf { shown.isEmpty() })
    return when (val target = form.target) {
        is OtpTarget.Invalid -> TargetPathFieldState(PathStatus(target.message, PathTone.Error), null, suggestions)
        is OtpTarget.Existing -> TargetPathFieldState(hint("adds the otp to this entry", matches), "exists", matches)
        OtpTarget.New -> TargetPathFieldState(hint("new otp-only entry", suggestions), "new", suggestions)
        OtpTarget.Empty -> TargetPathFieldState(PathStatus(null), null, suggestions)
    }
}
