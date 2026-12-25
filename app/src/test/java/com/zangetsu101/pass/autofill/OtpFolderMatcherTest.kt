// SPDX-License-Identifier: GPL-3.0-or-later
package com.zangetsu101.pass.autofill

import com.zangetsu101.pass.passstore.PassEntry
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import java.io.File

class OtpFolderMatcherTest {
    @Test
    fun `FillTarget chooses Web for non-blank domains and App for null or blank domains`() {
        assertEquals(FillTarget.Web("github.com"), FillTarget.of("github.com", "com.android.chrome"))
        assertEquals(FillTarget.App("com.discord.android"), FillTarget.of(null, "com.discord.android"))
        assertEquals(FillTarget.App("com.discord.android"), FillTarget.of("   ", "com.discord.android"))
    }

    @Test
    fun `web domain matching ranks subdomain dash keys ahead of host labels and ignores ccSLDs, generic prefixes, and non-otp paths`() {
        val googleLabel = entry("otp/google/alice")
        val googleUpperOtp = entry("OTP/google/carol")
        val googleNonOtp = entry("google/alice")
        val googleDash = entry("otp/google-co-uk/bob")
        val loginTrap = entry("otp/login/trap")
        val coTrap = entry("otp/co/trap")
        val coUkTrap = entry("otp/co-uk/trap")
        val unrelated = entry("otp/gitlab/erin")
        val indexed = listOf(googleLabel, googleUpperOtp, googleNonOtp, googleDash, loginTrap, coTrap, coUkTrap, unrelated)

        assertEquals(
            listOf(googleDash, googleLabel, googleUpperOtp),
            otpFolderMatches(FillTarget.Web("login.google.co.uk"), indexed),
        )
    }

    @Test
    fun `single-TLD web domains and single-label hosts match their otp folders`() {
        val githubLabel = entry("otp/github/alice")
        val githubDash = entry("otp/github-com/bob")
        val comTrap = entry("otp/com/trap")
        val localhostOtp = entry("otp/localhost/alice")

        assertEquals(
            listOf(githubDash, githubLabel),
            otpFolderMatches(FillTarget.Web("github.com"), listOf(githubLabel, githubDash, comTrap)),
        )
        assertEquals(
            listOf(localhostOtp),
            otpFolderMatches(FillTarget.Web("localhost"), listOf(localhostOtp, githubLabel)),
        )
    }

    @Test
    fun `three-label non-ccSLD ccTLDs and three-letter TLDs with a co label keep only one TLD segment`() {
        val githubDeDash = entry("otp/github-de/bob")
        val githubDeLabel = entry("otp/github/alice")
        assertEquals(
            listOf(githubDeDash, githubDeLabel),
            otpFolderMatches(FillTarget.Web("login.github.de"), listOf(githubDeLabel, githubDeDash)),
        )

        val coComDash = entry("otp/co-com/bob")
        val coComLabel = entry("otp/co/alice")
        assertEquals(
            listOf(coComDash, coComLabel),
            otpFolderMatches(FillTarget.Web("app.co.com"), listOf(coComLabel, coComDash)),
        )
    }

    @Test
    fun `issuer folder, web domain, and package name matching ignore case`() {
        val githubMixed = entry("otp/GitHub/alice")
        val discordMixed = entry("otp/Discord/alice")

        assertEquals(
            listOf(githubMixed),
            otpFolderMatches(FillTarget.Web("GITHUB.COM"), listOf(githubMixed, discordMixed)),
        )
        assertEquals(
            listOf(discordMixed),
            otpFolderMatches(FillTarget.App("com.DISCORD.android"), listOf(githubMixed, discordMixed)),
        )
    }

    @Test
    fun `native app package matching ranks reversed dash keys ahead of app labels and skips single-segment packages`() {
        val discordLabel = entry("otp/discord/alice")
        val discordDash = entry("otp/discord-com/bob")
        val androidTrap = entry("otp/android/trap")
        val comTrap = entry("otp/com/trap")
        val indexed = listOf(discordLabel, discordDash, androidTrap, comTrap)

        assertEquals(
            listOf(discordDash, discordLabel),
            otpFolderMatches(FillTarget.App("com.discord.android"), indexed),
        )
        assertEquals(emptyList<PassEntry>(), otpFolderMatches(FillTarget.App("discord"), indexed))
    }

    @Test
    fun `flat otp root entries and card entries under otp are excluded`() {
        val flatOtp = entry("otp/alice")
        val cardUnderOtp = entry("otp/cards/visa/daily", isCard = true)

        assertEquals(emptyList<PassEntry>(), otpFolderMatches(FillTarget.Web("otp.example.com"), listOf(flatOtp)))
        assertEquals(emptyList<PassEntry>(), otpFolderMatches(FillTarget.Web("visa.com"), listOf(cardUnderOtp)))
    }

    private fun entry(
        path: String,
        isCard: Boolean = false,
    ): PassEntry {
        val segments = path.split("/")
        return PassEntry(
            path = path,
            domain = segments[segments.size - 2],
            username = segments.last(),
            encryptedFile = File("$path.gpg"),
            isCard = isCard,
        )
    }
}
