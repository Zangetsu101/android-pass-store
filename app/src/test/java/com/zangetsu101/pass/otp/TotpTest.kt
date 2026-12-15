// SPDX-License-Identifier: GPL-3.0-or-later
package com.zangetsu101.pass.otp

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.MethodSource

class TotpTest {
    @Test
    fun `accept spaces in label and issuer`() {
        val otp = parseOtp("otpauth://totp/Amazon Web Services:root@acme?secret=JBSWY3DPEHPK3PXP&issuer=Amazon Web Services") as Otp.Totp
        assertEquals("282760", otp.code(0))
    }

    @Test
    fun `accept spaces and hyphens in secret`() {
        for (secret in listOf("JBSW Y3DP EHPK 3PXP", "jbsw-y3dp-ehpk-3pxp")) {
            val otp = parseOtp("otpauth://totp/Acme:alice?secret=$secret") as Otp.Totp
            assertEquals("282760", otp.code(0))
        }
    }

    @Test
    fun `accept pipe in issuer parameter`() {
        val otp = parseOtp("otpauth://totp/Acme:alice?secret=JBSWY3DPEHPK3PXP&issuer=Acme|Co") as Otp.Totp
        assertEquals("282760", otp.code(0))
    }

    @Test
    fun `accept leading spaces and tabs`() {
        val otp = parseOtp(" \t otpauth://totp/Acme:alice?secret=JBSWY3DPEHPK3PXP") as Otp.Totp
        assertEquals("282760", otp.code(0))
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("rfc6238Vectors")
    fun `RFC 6238 appendix B vectors for all algorithms`(
        algorithm: String,
        secret: String,
        expected: List<String>,
    ) {
        val otp = Otp.Totp(secret.toByteArray(), 8, 30, algorithm)
        assertEquals(expected, listOf(59L, 1111111109L, 1111111111L, 1234567890L, 2000000000L, 20000000000L).map(otp::code))
    }

    @Test
    fun `parse defaults percent encoding lowercase and padding`() {
        for (secret in listOf("gezdgnbvgy3tqojqgezdgnbvgy3tqojq", "GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ")) {
            val otp = parseOtp("otpauth://totp/test?secret=$secret") as Otp.Totp
            assertEquals("287082", otp.code(59))
            assertEquals(30L, otp.period)
            assertEquals("SHA1", otp.algorithm)
        }
        val padded = parseOtp("otpauth://totp/a%20b?secret=MY%3D%3D%3D%3D%3D%3D") as Otp.Totp
        assertEquals("531249", padded.code(0))
    }

    @Test
    fun `URI selects SHA256 SHA512 and arbitrary positive periods`() {
        val base = "otpauth://totp/test?secret=GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ&digits=8&period=1"
        val sha256 = parseOtp("$base&algorithm=SHA256") as Otp.Totp
        assertEquals("SHA256", sha256.algorithm)
        assertEquals("24465435", sha256.code(59))
        assertEquals(1L, sha256.secondsRemaining(59))
        val sha512 = parseOtp("$base&algorithm=SHA512") as Otp.Totp
        assertEquals("SHA512", sha512.algorithm)
        assertEquals("91587042", sha512.code(59))
        assertEquals(1L, sha512.secondsRemaining(59))
        val otp = parseOtp("otpauth://totp/test?secret=MY&period=9223372036854775807") as Otp.Totp
        assertEquals(Long.MAX_VALUE - 1, otp.secondsRemaining(1))
    }

    @Test
    fun `the algorithm parameter ignores case`() {
        val otp = parseOtp("otpauth://totp/test?secret=GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ&algorithm=sha256&digits=8&period=1") as Otp.Totp
        assertEquals("SHA256", otp.algorithm)
        assertEquals("24465435", otp.code(59))
    }

    @Test
    fun `custom period digits and rollover`() {
        val otp = parseOtp("otpauth://totp/test?secret=GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ&digits=7&period=17&algorithm=SHA1") as Otp.Totp
        assertEquals("4755224", otp.code(0))
        assertEquals("4755224", otp.code(16))
        assertEquals("4287082", otp.code(17))
        assertEquals(17L, otp.secondsRemaining(0))
        assertEquals(1L, otp.secondsRemaining(16))
        assertEquals(17L, otp.secondsRemaining(17))
    }

    @Test
    fun `reject invalid parameters`() {
        val base = "otpauth://totp/test?secret=GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ"
        for (line in listOf(
            "otpauth://",
            "otpauth://totp/test",
            "$base&digits=5",
            "$base&digits=9",
            "$base&period=0",
            "$base&period=-1",
            "$base&period=abc",
            "$base&algorithm=MD5",
            "$base&digits=6&digits=8",
            "otpauth://totp/test?secret=INVALID0",
            "otpauth://totp/test?secret=A",
            "otpauth://totp/test?secret=MZ",
            "otpauth://totp/test?secret=MY%3D%3D",
            "otpauth://totp/test?issuer=Acme",
            "$base%",
        )) {
            assertEquals(OtpProblem.Malformed, (parseOtp(line) as Otp.Invalid).problem, line)
        }
        assertEquals(OtpProblem.Hotp, (parseOtp("otpauth://hotp/test?secret=MY&counter=0") as Otp.Invalid).problem)
    }

    @Test
    fun `the text of a TOTP leaves out the secret`() {
        assertEquals(
            "Totp(digits=6, period=30, algorithm=SHA1, label=OtpLabel(issuer=null, account=test))",
            parseOtp("otpauth://totp/test?secret=GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ").toString(),
        )
    }

    @Test
    fun `keep the issuer and the account from the label`() {
        val otp = parseOtp("otpauth://totp/GitLab:alice?secret=JBSWY3DPEHPK3PXP&issuer=GitLab") as Otp.Totp
        assertEquals(OtpLabel("GitLab", "alice"), otp.label)
        assertEquals("GitLab · alice", otp.label.name)
    }

    @Test
    fun `decode the label and prefer the issuer parameter`() {
        val encoded = parseOtp("otpauth://totp/Amazon%20Web%20Services:alice%40corp.com?secret=JBSWY3DPEHPK3PXP") as Otp.Totp
        assertEquals(OtpLabel("Amazon Web Services", "alice@corp.com"), encoded.label)
        val renamed = parseOtp("otpauth://totp/Old:alice?secret=JBSWY3DPEHPK3PXP&issuer=New") as Otp.Totp
        assertEquals(OtpLabel("New", "alice"), renamed.label)
    }

    @Test
    fun `a label can have only an account or no name`() {
        val account = parseOtp("otpauth://totp/alice?secret=JBSWY3DPEHPK3PXP") as Otp.Totp
        assertEquals(OtpLabel(null, "alice"), account.label)
        assertEquals("alice", account.label.name)
        val issuerOnly = parseOtp("otpauth://totp/alice?secret=JBSWY3DPEHPK3PXP&issuer=Acme") as Otp.Totp
        assertEquals(OtpLabel("Acme", "alice"), issuerOnly.label)
        val none = parseOtp("otpauth://totp/?secret=JBSWY3DPEHPK3PXP") as Otp.Totp
        assertEquals(OtpLabel(null, null), none.label)
        assertEquals(null, none.label.name)
    }

    @Test
    fun `decode the label as a URI path`() {
        val cases =
            mapOf(
                "otpauth://totp/A+B:alice?secret=MY" to OtpLabel("A+B", "alice"),
                "otpauth://totp/Acme:100%25?secret=MY" to OtpLabel("Acme", "100%"),
                "otpauth://totp/Acme:50%?secret=MY" to OtpLabel("Acme", "50%"),
                "otpauth://totp/Acme:alice?secret=MY&issuer=%20" to OtpLabel("Acme", "alice"),
            )
        for ((line, label) in cases) assertEquals(label, parseOtp(line).label, line)
    }

    @Test
    fun `a broken query keeps the label but not the issuer parameter`() {
        assertEquals(OtpLabel("Acme", "alice"), parseOtp("otpauth://totp/Acme:alice?secret=MY&issuer=New&bad").label)
    }

    @Test
    fun `read the label of a link that pass cannot use`() {
        assertEquals(OtpLabel("Example", "alice"), (parseOtp("otpauth://hotp/Example:alice?secret=MY&counter=0") as Otp.Invalid).label)
        assertEquals(OtpLabel("Acme", "bob"), (parseOtp("otpauth://totp/x:bob?secret=1&issuer=Acme") as Otp.Invalid).label)
        assertEquals(null, (parseOtp("https://example.com") as Otp.Invalid).label)
    }

    companion object {
        @JvmStatic
        fun rfc6238Vectors(): List<Arguments> =
            listOf(
                Arguments.of(
                    "SHA1",
                    "12345678901234567890",
                    listOf("94287082", "07081804", "14050471", "89005924", "69279037", "65353130"),
                ),
                Arguments.of(
                    "SHA256",
                    "12345678901234567890123456789012",
                    listOf("46119246", "68084774", "67062674", "91819424", "90698825", "77737706"),
                ),
                Arguments.of(
                    "SHA512",
                    "1234567890123456789012345678901234567890123456789012345678901234",
                    listOf("90693936", "25091201", "99943326", "93441116", "38618901", "47863826"),
                ),
            )
    }
}
