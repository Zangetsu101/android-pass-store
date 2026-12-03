// SPDX-License-Identifier: GPL-3.0-or-later
package com.zangetsu101.pass.otp

import java.net.URLDecoder
import java.nio.ByteBuffer
import java.util.Locale
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

sealed interface Otp {
    /** The name in the link. It is null for an [Invalid] line that is not an `otpauth://` link. */
    val label: OtpLabel?

    class Totp internal constructor(
        private val secret: ByteArray,
        val digits: Int,
        val period: Long,
        val algorithm: String,
        override val label: OtpLabel = OtpLabel.None,
    ) : Otp {
        fun code(epochSeconds: Long): String {
            val mac = Mac.getInstance("Hmac$algorithm")
            mac.init(SecretKeySpec(secret, "Hmac$algorithm"))
            val hash = mac.doFinal(ByteBuffer.allocate(8).putLong(epochSeconds / period).array())
            val offset = hash.last().toInt() and 15
            val binary = ByteBuffer.wrap(hash, offset, 4).int and Int.MAX_VALUE
            val modulus =
                when (digits) {
                    6 -> 1_000_000
                    7 -> 10_000_000
                    else -> 100_000_000
                }
            return (binary % modulus).toString().padStart(digits, '0')
        }

        fun secondsRemaining(epochSeconds: Long): Long = period - epochSeconds % period

        override fun toString(): String = "Totp(digits=$digits, period=$period, algorithm=$algorithm, label=$label)"
    }

    /** [label] is null when the line is not an `otpauth://` link. */
    data class Invalid(
        val problem: OtpProblem,
        override val label: OtpLabel? = null,
    ) : Otp {
        val reason: String get() = problem.message
    }
}

enum class OtpProblem(
    val message: String,
) {
    Malformed("invalid otpauth uri"),
    Hotp("hotp is not supported"),
}

/** The issuer and the account from the label of an `otpauth://` link. They are not secret. */
data class OtpLabel(
    val issuer: String?,
    val account: String?,
) {
    /** The text that the otp card shows, such as `GitLab · alice`, or null when the link has no name. */
    val name: String? get() = listOfNotNull(issuer, account).joinToString(" · ").ifEmpty { null }

    companion object {
        val None = OtpLabel(null, null)
    }
}

private val otpPattern = Regex("""^otpauth://(totp|hotp)(/(([^:?]+)?(:([^:?]*))?)(:([0-9]+))?)?\?(.+)$""")

/** Never put the text of an exception in the result, because it can contain the secret URI. */
fun parseOtp(line: String): Otp {
    val match = otpPattern.matchEntire(line.trimStart(' ', '\t')) ?: return Otp.Invalid(OtpProblem.Malformed)
    val parameters =
        try {
            parameters(match.groupValues[9])
        } catch (_: Exception) {
            return Otp.Invalid(OtpProblem.Malformed, label(match, null))
        }
    val label = label(match, parameters["issuer"])
    if (match.groupValues[1] == "hotp") return Otp.Invalid(OtpProblem.Hotp, label)
    return try {
        val digits = parameters["digits"]?.toInt() ?: 6
        require(digits in 6..8)
        val period = parameters["period"]?.toLong() ?: 30L
        require(period > 0)
        val algorithm = (parameters["algorithm"] ?: "SHA1").uppercase(Locale.ROOT)
        require(algorithm in setOf("SHA1", "SHA256", "SHA512"))
        val secret = requireNotNull(parameters["secret"]).replace(" ", "").replace("-", "")
        Otp.Totp(decodeBase32(secret), digits, period, algorithm, label)
    } catch (_: Exception) {
        Otp.Invalid(OtpProblem.Malformed, label)
    }
}

private fun parameters(query: String): Map<String, String> {
    val parameters = mutableMapOf<String, String>()
    for (part in query.split('&')) {
        val pair = part.split('=', limit = 2)
        require(pair.size == 2)
        val key = URLDecoder.decode(pair[0], "UTF-8")
        require(key !in parameters)
        parameters[key] = URLDecoder.decode(pair[1], "UTF-8")
    }
    return parameters
}

/** The label is `issuer:account` or `account`. The `issuer` parameter wins over the prefix. */
private fun label(
    match: MatchResult,
    issuerParameter: String?,
): OtpLabel {
    // A label is a URI path, so `+` stays a plus sign. A broken escape keeps the raw text.
    fun decoded(index: Int): String? {
        val raw = match.groupValues[index]
        val text = runCatching { URLDecoder.decode(raw.replace("+", "%2B"), "UTF-8") }.getOrDefault(raw)
        return text.trim().ifEmpty { null }
    }
    val hasPrefix = match.groupValues[5].isNotEmpty()
    val prefix = if (hasPrefix) decoded(4) else null
    val account = if (hasPrefix) decoded(6) else decoded(4)
    return OtpLabel(issuerParameter?.trim()?.ifEmpty { null } ?: prefix, account)
}

private fun decodeBase32(encoded: String): ByteArray {
    require(encoded.all { it in 'A'..'Z' || it in 'a'..'z' || it in '2'..'7' || it == '=' })
    val value = encoded.uppercase(Locale.ROOT).trimEnd('=')
    require(value.isNotEmpty() && value.length % 8 in setOf(0, 2, 4, 5, 7))
    require(encoded.drop(value.length).all { it == '=' })
    require(encoded.length == value.length || encoded.length == ((value.length + 7) / 8) * 8)
    var buffer = 0
    var bits = 0
    val result = ArrayList<Byte>()
    for (char in value) {
        val digit = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567".indexOf(char)
        require(digit >= 0)
        buffer = (buffer shl 5) or digit
        bits += 5
        if (bits >= 8) {
            bits -= 8
            result.add((buffer shr bits).toByte())
        }
    }
    require(buffer and ((1 shl bits) - 1) == 0)
    return result.toByteArray()
}
