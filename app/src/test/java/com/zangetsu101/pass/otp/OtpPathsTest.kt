// SPDX-License-Identifier: GPL-3.0-or-later
package com.zangetsu101.pass.otp

import com.zangetsu101.pass.passstore.PassEntry
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import java.io.File

class OtpPathsTest {
    private fun entry(
        path: String,
        isCard: Boolean = false,
    ): PassEntry {
        val parts = path.split('/')
        val domain = if (parts.size > 1) parts[parts.size - 2] else null
        return PassEntry("$path.gpg", domain, parts.last(), File("$path.gpg"), isCard)
    }

    private val store =
        listOf(
            entry("dev/github.com/alice-work"),
            entry("dev/github.com/alice"),
            entry("dev/gitlab.com/alice"),
            entry("proton.me"),
            entry("mail/tutanota.com"),
            entry("work/aws.amazon.com/alice"),
            entry("cards/github.com/alice", isCard = true),
        )

    @Test
    fun `the issuer matches the first label of the domain and the account ranks the matches`() {
        assertEquals(
            listOf("dev/github.com/alice", "dev/github.com/alice-work"),
            otpTargetMatches(OtpLabel("GitHub", "alice"), store),
        )
        assertEquals(listOf("dev/gitlab.com/alice"), otpTargetMatches(OtpLabel("GitLab", "alice@corp.com"), store))
    }

    @Test
    fun `the issuer matches the file name of a Flat Store entry`() {
        assertEquals(listOf("proton.me"), otpTargetMatches(OtpLabel("Proton", "alice@proton.me"), store))
        assertEquals(listOf("mail/tutanota.com"), otpTargetMatches(OtpLabel("Tutanota", "alice"), store))
    }

    @Test
    fun `no issuer or another issuer gives no match and cards never match`() {
        assertEquals(emptyList<String>(), otpTargetMatches(OtpLabel(null, "alice"), store))
        assertEquals(emptyList<String>(), otpTargetMatches(OtpLabel("Amazon Web Services", "alice"), store))
        assertEquals(
            emptyList<String>(),
            otpTargetMatches(OtpLabel("GitHub", "alice"), listOf(entry("cards/github.com/alice", isCard = true))),
        )
    }

    @Test
    fun `a new entry goes to otp, the issuer slug and the account`() {
        assertEquals("otp/github/alice", defaultOtpPath(OtpLabel("GitHub", "alice")))
        assertEquals("otp/amazon-web-services/alice@corp.com", defaultOtpPath(OtpLabel("Amazon Web Services", "alice@corp.com")))
        assertEquals("otp/alice", defaultOtpPath(OtpLabel(null, "alice")))
        assertEquals("otp/acme/a-b", defaultOtpPath(OtpLabel("Acme", "a/b")))
        assertEquals("otp/acme", defaultOtpPath(OtpLabel("Acme", null)))
        assertEquals("", defaultOtpPath(OtpLabel(null, null)))
    }

    @Test
    fun `the issuer folder of a new entry has no dot, so autofill does not read it as a site`() {
        assertEquals("otp/example-com/alice", defaultOtpPath(OtpLabel("example.com", "alice")))
    }
}
