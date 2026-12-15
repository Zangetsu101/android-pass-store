// SPDX-License-Identifier: GPL-3.0-or-later
package com.zangetsu101.pass.addotp

import com.zangetsu101.pass.browser.create.EntryPathOptions
import com.zangetsu101.pass.browser.create.PathStatus
import com.zangetsu101.pass.browser.create.PathTone
import com.zangetsu101.pass.otp.Otp
import com.zangetsu101.pass.otp.parseOtp
import com.zangetsu101.pass.passstore.PassEntry
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import java.io.File

class TargetPathFieldStateTest {
    private val otp = parseOtp("otpauth://totp/GitHub:alice?secret=JBSWY3DPEHPK3PXP") as Otp.Totp
    private val github = PassEntry("dev/github.com/alice.gpg", "github.com", "alice", File("dev/github.com/alice.gpg"))
    private val options = EntryPathOptions(listOf("dev/github.com/alice", "dev/github.com/alice-work"), setOf("dev", "dev/github.com"))

    private fun field(
        path: String,
        target: OtpTarget,
        otherMatches: List<String> = emptyList(),
    ) = targetPathField(AddOtpUiState.Form(otp, path, target, otherMatches), options)

    private val TargetPathFieldState.summary get() = Triple(status, tag, suggestions.map { it.path })

    @Test
    fun `an entry gets the exists tag, and its other matches replace the hint`() {
        assertEquals(
            Triple(PathStatus("adds the otp to this entry"), "exists", emptyList<String>()),
            field("dev/github.com/alice", OtpTarget.Existing(github)).summary,
        )
        assertEquals(
            Triple(PathStatus(null), "exists", listOf("dev/github.com/alice-work")),
            field("dev/github.com/alice", OtpTarget.Existing(github), listOf("dev/github.com/alice-work")).summary,
        )
    }

    @Test
    fun `a new path gets the new tag, and fuzzy suggestions replace the hint`() {
        assertEquals(Triple(PathStatus("new otp-only entry"), "new", emptyList<String>()), field("otp/acme/zed", OtpTarget.New).summary)
        assertEquals(
            Triple(PathStatus(null), "new", listOf("dev/github.com")),
            field("dev/github", OtpTarget.New).summary,
        )
    }

    @Test
    fun `an invalid path shows its error with no tag, and an empty path shows nothing`() {
        assertEquals(
            Triple(PathStatus("a card cannot hold an otp", PathTone.Error), null, emptyList<String>()),
            field("cards/visa/x", OtpTarget.Invalid("a card cannot hold an otp")).summary,
        )
        assertEquals(Triple(PathStatus(null), null, emptyList<String>()), field("", OtpTarget.Empty).summary)
    }

    @Test
    fun `an invalid path shows its error together with the fuzzy suggestions`() {
        assertEquals(
            Triple(
                PathStatus("a folder name cannot end with a space or dot", PathTone.Error),
                null,
                listOf("dev/github.com/alice", "dev/github.com/alice-work"),
            ),
            field("dev./alice", OtpTarget.Invalid("a folder name cannot end with a space or dot")).summary,
        )
    }
}
