// SPDX-License-Identifier: GPL-3.0-or-later
package com.zangetsu101.pass.otp

import com.zangetsu101.pass.passstore.PassEntry
import com.zangetsu101.pass.passstore.PassStoreImpl
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

class OtpPathsTest {
    @TempDir lateinit var root: File

    private fun index(vararg paths: String): List<PassEntry> {
        paths.forEach { File(root, "$it.gpg").apply { parentFile?.mkdirs() }.writeText("ciphertext") }
        return runBlocking { PassStoreImpl({ root }, Dispatchers.Unconfined).buildIndex() }
    }

    private val store by lazy {
        index(
            "dev/github.com/alice-work",
            "dev/github.com/alice",
            "dev/gitlab.com/alice",
            "proton.me",
            "mail/tutanota.com",
            "work/aws.amazon.com/alice",
            "cards/github.com/alice",
        )
    }

    @Test
    fun `the issuer matches the first label of the domain and the account ranks the matches`() {
        assertEquals(
            listOf("dev/github.com/alice", "dev/github.com/alice-work"),
            otpTargetMatches(OtpLabel("GitHub", "alice"), store),
        )
        assertEquals(listOf("dev/gitlab.com/alice"), otpTargetMatches(OtpLabel("GitLab", "alice@corp.com"), store))
    }

    @Test
    fun `the account part before the at sign ranks an entry first`() {
        assertEquals(
            listOf("dev/github.com/alice", "dev/github.com/alice-work"),
            otpTargetMatches(OtpLabel("GitHub", "alice@example.com"), store),
        )
        assertEquals(
            listOf("dev/github.com/alice-work", "dev/github.com/alice"),
            otpTargetMatches(OtpLabel("GitHub", "alice-work"), store),
        )
    }

    @Test
    fun `the issuer matches the file name of a Flat Store entry`() {
        assertEquals(listOf("proton.me"), otpTargetMatches(OtpLabel("Proton", "alice@proton.me"), store))
        assertEquals(listOf("mail/tutanota.com"), otpTargetMatches(OtpLabel("Tutanota", "alice"), store))
    }

    @Test
    fun `no issuer, another issuer or an issuer with no letters gives no match, and cards never match`() {
        assertEquals(emptyList<String>(), otpTargetMatches(OtpLabel(null, "alice"), store))
        assertEquals(emptyList<String>(), otpTargetMatches(OtpLabel("Amazon Web Services", "alice"), store))
        assertEquals(emptyList<String>(), otpTargetMatches(OtpLabel("!!!", "alice"), store))
        val cards = store.filter { it.isCard }
        assertEquals(listOf("cards/github.com/alice.gpg"), cards.map { it.path })
        assertEquals(emptyList<String>(), otpTargetMatches(OtpLabel("GitHub", "alice"), cards))
    }

    @Test
    fun `the issuer and the account ignore case`() {
        val entries = index("dev/GitHub.com/Aaron", "dev/GitHub.com/Alice")
        assertEquals(
            listOf("dev/GitHub.com/Alice", "dev/GitHub.com/Aaron"),
            otpTargetMatches(OtpLabel("GITHUB", "ALICE@corp.com"), entries),
        )
    }

    @Test
    fun `a file name with no dot is not a Flat Store site`() {
        val entries = index("notes/proton", "proton")
        assertEquals(emptyList<String>(), otpTargetMatches(OtpLabel("Proton", "alice"), entries))
    }

    @Test
    fun `a new OTP-only Entry goes to otp, the issuer slug and the account`() {
        assertEquals("otp/github/alice", defaultOtpPath(OtpLabel("GitHub", "alice")))
        assertEquals("otp/amazon-web-services/alice@corp.com", defaultOtpPath(OtpLabel("Amazon Web Services", "alice@corp.com")))
        assertEquals("otp/alice", defaultOtpPath(OtpLabel(null, "alice")))
        assertEquals("otp/acme/a-b", defaultOtpPath(OtpLabel("Acme", "a/b")))
        assertEquals("otp/acme", defaultOtpPath(OtpLabel("Acme", null)))
        assertEquals("", defaultOtpPath(OtpLabel(null, null)))
        assertEquals("otp/alice", defaultOtpPath(OtpLabel("!!!", "alice")))
    }

    @Test
    fun `the issuer folder of a new OTP-only Entry has no dot, so autofill does not read it as a site`() {
        assertEquals("otp/example-com/alice", defaultOtpPath(OtpLabel("example.com", "alice")))
    }
}
