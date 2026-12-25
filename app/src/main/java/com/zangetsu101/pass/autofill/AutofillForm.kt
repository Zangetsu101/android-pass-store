// SPDX-License-Identifier: GPL-3.0-or-later
package com.zangetsu101.pass.autofill

import android.content.Intent
import android.text.InputType
import android.view.View
import android.view.autofill.AutofillId
import androidx.autofill.HintConstants
import androidx.core.content.IntentCompat
import java.util.Locale

enum class FillKind { Login, Card, Otp }

data class FormNode(
    val id: AutofillId,
    val autofillHints: List<String?> = emptyList(),
    val inputType: Int = 0,
    val htmlAttributes: List<Pair<String, String>> = emptyList(),
)

data class OtpFormFields(
    val ids: List<AutofillId>,
)

sealed interface AutofillForm {
    val ids: List<AutofillId>
    val kind: FillKind

    fun putInto(intent: Intent)

    data class Login(
        val usernameId: AutofillId?,
        val passwordId: AutofillId?,
        val otp: OtpFormFields? = null,
    ) : AutofillForm {
        override val ids: List<AutofillId>
            get() = listOfNotNull(usernameId, passwordId) + otp?.ids.orEmpty()
        override val kind: FillKind get() = FillKind.Login

        override fun putInto(intent: Intent) {
            intent.putExtra(EXTRA_FORM_KIND, KIND_LOGIN)
            usernameId?.let { intent.putExtra(EXTRA_USERNAME_ID, it) }
            passwordId?.let { intent.putExtra(EXTRA_PASSWORD_ID, it) }
            otp?.putInto(intent)
        }
    }

    data class Card(
        val fields: CardFormFields,
    ) : AutofillForm {
        override val ids: List<AutofillId> get() = fields.ids
        override val kind: FillKind get() = FillKind.Card

        override fun putInto(intent: Intent) {
            intent.putExtra(EXTRA_FORM_KIND, KIND_CARD)
            fields.putInto(intent)
        }
    }

    data class Otp(
        val fields: OtpFormFields,
    ) : AutofillForm {
        override val ids: List<AutofillId> get() = fields.ids
        override val kind: FillKind get() = FillKind.Otp

        override fun putInto(intent: Intent) {
            intent.putExtra(EXTRA_FORM_KIND, KIND_OTP)
            fields.putInto(intent)
        }
    }

    companion object {
        private const val EXTRA_FORM_KIND = "autofill_form_kind"
        private const val EXTRA_USERNAME_ID = "username_autofill_id"
        private const val EXTRA_PASSWORD_ID = "password_autofill_id"
        private const val EXTRA_OTP_IDS = "otp_autofill_ids"
        private const val KIND_LOGIN = "login"
        private const val KIND_CARD = "card"
        private const val KIND_OTP = "otp"

        private fun OtpFormFields.putInto(intent: Intent) {
            intent.putParcelableArrayListExtra(EXTRA_OTP_IDS, ArrayList(ids))
        }

        private fun otpFrom(intent: Intent): OtpFormFields? {
            val ids = IntentCompat.getParcelableArrayListExtra(intent, EXTRA_OTP_IDS, AutofillId::class.java)
            return ids?.takeIf { it.isNotEmpty() }?.let(::OtpFormFields)
        }

        fun from(intent: Intent): AutofillForm? =
            when (intent.getStringExtra(EXTRA_FORM_KIND)) {
                KIND_CARD -> {
                    val fields = CardFormFields.from(intent)
                    fields.takeIf { it.ids.isNotEmpty() }?.let(AutofillForm::Card)
                }

                KIND_OTP -> {
                    otpFrom(intent)?.let(AutofillForm::Otp)
                }

                KIND_LOGIN -> {
                    val usernameId = IntentCompat.getParcelableExtra(intent, EXTRA_USERNAME_ID, AutofillId::class.java)
                    val passwordId = IntentCompat.getParcelableExtra(intent, EXTRA_PASSWORD_ID, AutofillId::class.java)
                    if (usernameId == null && passwordId == null) null else Login(usernameId, passwordId, otpFrom(intent))
                }

                else -> {
                    null
                }
            }
    }
}

fun classifyForm(nodes: List<FormNode>): AutofillForm? {
    var numberNode: FormNode? = null
    var cvvNode: FormNode? = null
    var expiryMonthNode: FormNode? = null
    var expiryYearNode: FormNode? = null
    var expiryDateNode: FormNode? = null
    var cardholderNode: FormNode? = null

    for (node in nodes) {
        val field = classifyCardField(node.autofillHints.toTypedArray(), node.htmlAttributes.ifEmpty { null }) ?: continue
        when (field) {
            CardField.Number -> if (numberNode == null) numberNode = node
            CardField.SecurityCode -> if (cvvNode == null) cvvNode = node
            CardField.ExpiryMonth -> if (expiryMonthNode == null) expiryMonthNode = node
            CardField.ExpiryYear -> if (expiryYearNode == null) expiryYearNode = node
            CardField.ExpiryDate -> if (expiryDateNode == null) expiryDateNode = node
            CardField.Cardholder -> if (cardholderNode == null) cardholderNode = node
        }
    }

    if (numberNode != null || cvvNode != null) {
        return AutofillForm.Card(
            CardFormFields(
                numberId = numberNode?.id,
                cvvId = cvvNode?.id,
                expiryMonthId = expiryMonthNode?.id,
                expiryYearId = expiryYearNode?.id,
                expiryDateId = expiryDateNode?.id,
                cardholderId = cardholderNode?.id,
                expiryYearDigits = expiryYearNode?.let { cardYearDigits(it.htmlAttributes.ifEmpty { null }) },
                expiryDateDigits = expiryDateNode?.let { cardYearDigits(it.htmlAttributes.ifEmpty { null }) },
            ),
        )
    }

    val otpMatches = nodes.mapNotNull { node -> classifyOtpNode(node)?.let { node to it } }
    val otpNodeIds = otpMatches.mapTo(mutableSetOf()) { it.first.id }
    val otpFields = buildOtpFormFields(otpMatches)

    val usernameId = nodes.firstOrNull { it.id !in otpNodeIds && isUsernameNode(it) }?.id
    val passwordId = nodes.firstOrNull { it.id !in otpNodeIds && isPasswordNode(it) }?.id

    if (usernameId != null || passwordId != null) {
        return AutofillForm.Login(usernameId, passwordId, otpFields)
    }

    return otpFields?.let(AutofillForm::Otp)
}

private sealed interface OtpNodeMatch {
    data class Positioned(
        val position: Int,
    ) : OtpNodeMatch

    data object Unpositioned : OtpNodeMatch
}

private fun buildOtpFormFields(matches: List<Pair<FormNode, OtpNodeMatch>>): OtpFormFields? {
    if (matches.isEmpty()) return null
    val positioned =
        matches
            .mapNotNull { (node, match) -> (match as? OtpNodeMatch.Positioned)?.let { it.position to node.id } }
            .distinctBy { it.first }
            .sortedBy { it.first }
    if (positioned.isNotEmpty()) return OtpFormFields(positioned.map { it.second })

    val nodes = matches.map { it.first }
    val isSplitBoxes = nodes.size in 6..8 || (nodes.size >= 2 && nodes.all(::isSingleCharInput))
    return OtpFormFields(if (isSplitBoxes) nodes.map { it.id } else listOf(nodes.first().id))
}

private fun isSingleCharInput(node: FormNode): Boolean =
    node.htmlAttributes.firstOrNull { it.first.equals("maxlength", ignoreCase = true) }?.second == "1"

private fun classifyOtpNode(node: FormNode): OtpNodeMatch? {
    node.autofillHints
        .firstNotNullOfOrNull { hint -> hint?.let { SMS_OTP_POSITION_HINTS[it.lowercase(Locale.ROOT)] } }
        ?.let { return OtpNodeMatch.Positioned(it) }
    if (node.autofillHints.any { hint -> hint?.lowercase(Locale.ROOT) in OTP_HINTS }) return OtpNodeMatch.Unpositioned
    if (CHROME_OTP_ATTRIBUTES.any { attr ->
            node.htmlAttributes.any { it.first == attr && it.second == "ONE_TIME_CODE" }
        }
    ) {
        return OtpNodeMatch.Unpositioned
    }
    val autocomplete = node.htmlAttributes.firstOrNull { it.first.equals("autocomplete", ignoreCase = true) }?.second
    if (autocomplete != null && autocomplete.split(WHITESPACE).any { it.equals("one-time-code", ignoreCase = true) }) {
        return OtpNodeMatch.Unpositioned
    }
    if (hasExplicitLoginHint(node)) return null
    val typeAttr =
        node.htmlAttributes
            .firstOrNull { it.first == "type" }
            ?.second
            ?.lowercase(Locale.ROOT)
    if (typeAttr != null && typeAttr !in OTP_HTML_TYPES) return null
    return if (node.htmlAttributes
            .filter { it.first == "name" || it.first == "id" }
            .any { (_, value) -> matchesOtpIdentifier(value) }
    ) {
        OtpNodeMatch.Unpositioned
    } else {
        null
    }
}

private fun hasExplicitLoginHint(node: FormNode): Boolean =
    node.autofillHints.any { hint ->
        hint == View.AUTOFILL_HINT_PASSWORD ||
            hint == View.AUTOFILL_HINT_USERNAME ||
            hint == View.AUTOFILL_HINT_EMAIL_ADDRESS ||
            hint == View.AUTOFILL_HINT_PHONE
    }

private fun matchesOtpIdentifier(value: String): Boolean {
    val tokens =
        value
            .replace(CAMEL_BOUNDARY, " ")
            .lowercase(Locale.ROOT)
            .split(IDENTIFIER_DELIMITERS)
            .filter { it.isNotEmpty() }
    if (tokens.any { it in OTP_IDENTIFIER_TOKENS }) return true
    return tokens.zipWithNext().any { (first, second) -> first to second in OTP_IDENTIFIER_PAIRS }
}

private fun isPasswordNode(node: FormNode): Boolean {
    if (node.autofillHints.any { it == View.AUTOFILL_HINT_PASSWORD }) return true
    val inputType = node.inputType and InputType.TYPE_MASK_VARIATION
    return inputType == InputType.TYPE_TEXT_VARIATION_PASSWORD ||
        inputType == InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD ||
        inputType == InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD ||
        node.htmlAttributes.any { it.first == "type" && it.second == "password" }
}

private fun isUsernameNode(node: FormNode): Boolean {
    if (node.autofillHints.any {
            it == View.AUTOFILL_HINT_USERNAME ||
                it == View.AUTOFILL_HINT_EMAIL_ADDRESS ||
                it == View.AUTOFILL_HINT_PHONE
        }
    ) {
        return true
    }
    val inputType = node.inputType
    if ((inputType and InputType.TYPE_MASK_VARIATION) == InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS ||
        (inputType and InputType.TYPE_MASK_VARIATION) == InputType.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS ||
        (inputType and InputType.TYPE_MASK_CLASS) == InputType.TYPE_CLASS_PHONE
    ) {
        return true
    }
    val typeAttr = node.htmlAttributes.firstOrNull { it.first == "type" }?.second
    if (typeAttr == "tel" || typeAttr == "email") return true
    if (typeAttr == "text") {
        val nameAttr =
            node.htmlAttributes
                .firstOrNull { it.first == "name" || it.first == "id" }
                ?.second
                ?.lowercase(Locale.ROOT)
        return nameAttr != null &&
            (
                nameAttr.contains("email") || nameAttr.contains("user") || nameAttr.contains("login") ||
                    nameAttr.contains("identifier") || nameAttr.contains("phone") ||
                    nameAttr.contains("mobile") || nameAttr.contains("tel")
            )
    }
    return false
}

private val SMS_OTP_POSITION_HINTS: Map<String, Int> =
    (1..8).associateBy { HintConstants.generateSmsOtpHintForCharacterPosition(it).lowercase(Locale.ROOT) }

private val OTP_HINTS =
    setOf(
        HintConstants.AUTOFILL_HINT_2FA_APP_OTP.lowercase(Locale.ROOT),
        HintConstants.AUTOFILL_HINT_SMS_OTP.lowercase(Locale.ROOT),
        "one-time-code",
    )

private val CHROME_OTP_ATTRIBUTES = listOf("computed-autofill-hints", "crowdsourcing-autofill-hints", "ua-autofill-hints")
private val OTP_HTML_TYPES = setOf("text", "tel", "number")
private val OTP_IDENTIFIER_TOKENS = setOf("otp", "totp", "2fa", "mfa", "onetimecode", "authcode", "verificationcode")
private val OTP_IDENTIFIER_PAIRS = setOf("auth" to "code", "verification" to "code", "one" to "time", "two" to "factor")
private val WHITESPACE = Regex("""\s+""")
private val CAMEL_BOUNDARY = Regex("""(?<=[a-z0-9])(?=[A-Z])|(?<=[A-Z])(?=[A-Z][a-z])""")
private val IDENTIFIER_DELIMITERS = Regex("""[^a-z0-9]+""")
