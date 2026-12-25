// SPDX-License-Identifier: GPL-3.0-or-later
package com.zangetsu101.pass.autofill

import android.view.autofill.AutofillId
import android.view.autofill.AutofillValue
import com.zangetsu101.pass.decryption.DecryptedEntry
import com.zangetsu101.pass.otp.Otp
import com.zangetsu101.pass.otp.OtpProblem

internal enum class FillEmptyReason(
    val userMessage: String?,
) {
    MissingSecret(null),
    MissingOtp("no otp code in this entry"),
    HotpNotSupported(OtpProblem.Hotp.message),
    InvalidOtp(OtpProblem.Malformed.message),
    OtpLengthMismatch("otp code length doesn't match this form"),
}

internal sealed interface FillOutcome {
    data class Values(
        val fields: List<Pair<AutofillId, AutofillValue>>,
    ) : FillOutcome

    data class Empty(
        val reason: FillEmptyReason,
    ) : FillOutcome
}

/**
 * Resolves the values to write into [form] from [decrypted] at [epochSeconds].
 *
 * Login and card fills require a non-empty first-line secret; OTP fills read the first OTP Line and
 * work for both Password + OTP and OTP-only entries.
 */
internal fun resolveFill(
    form: AutofillForm,
    decrypted: DecryptedEntry,
    epochSeconds: Long,
): FillOutcome =
    when (form) {
        is AutofillForm.Login -> resolveLogin(form, decrypted, epochSeconds)
        is AutofillForm.Card -> resolveCard(form, decrypted)
        is AutofillForm.Otp -> resolveOtp(form.fields, decrypted, epochSeconds)
    }

private fun resolveLogin(
    form: AutofillForm.Login,
    decrypted: DecryptedEntry,
    epochSeconds: Long,
): FillOutcome {
    if (decrypted.text.secret.isEmpty()) return FillOutcome.Empty(FillEmptyReason.MissingSecret)
    val base =
        listOfNotNull(
            form.usernameId?.let { it to AutofillValue.forText(decrypted.username) },
            form.passwordId?.let { it to AutofillValue.forText(decrypted.text.login.password) },
        )
    if (base.isEmpty()) return FillOutcome.Empty(FillEmptyReason.MissingSecret)
    val otpValues = form.otp?.let { (resolveOtp(it, decrypted, epochSeconds) as? FillOutcome.Values)?.fields }.orEmpty()
    return FillOutcome.Values(base + otpValues)
}

private fun resolveCard(
    form: AutofillForm.Card,
    decrypted: DecryptedEntry,
): FillOutcome {
    if (decrypted.text.secret.isEmpty()) return FillOutcome.Empty(FillEmptyReason.MissingSecret)
    val card = decrypted.text.card
    val fields = form.fields
    val expiry = card.expiryDate
    val expiryDate = fields.expiryDateDigits?.let { expiry?.dateText(it) } ?: card.expiry
    val pairs =
        listOf(
            fields.numberId to card.number,
            fields.cvvId to card.cvv,
            fields.expiryMonthId to expiry?.month,
            fields.expiryYearId to expiry?.yearText(fields.expiryYearDigits),
            fields.expiryDateId to expiryDate,
            fields.cardholderId to card.cardholder,
        ).mapNotNull { (id, value) -> if (id != null && value != null) id to AutofillValue.forText(value) else null }
    return if (pairs.isEmpty()) FillOutcome.Empty(FillEmptyReason.MissingSecret) else FillOutcome.Values(pairs)
}

private fun resolveOtp(
    fields: OtpFormFields,
    decrypted: DecryptedEntry,
    epochSeconds: Long,
): FillOutcome {
    val otp =
        when (val parsed = decrypted.text.otp) {
            null -> {
                return FillOutcome.Empty(FillEmptyReason.MissingOtp)
            }

            is Otp.Invalid -> {
                return FillOutcome.Empty(
                    when (parsed.problem) {
                        OtpProblem.Hotp -> FillEmptyReason.HotpNotSupported
                        OtpProblem.Malformed -> FillEmptyReason.InvalidOtp
                    },
                )
            }

            is Otp.Totp -> {
                parsed
            }
        }
    val code = otp.code(epochSeconds)
    return when (fields.ids.size) {
        1 -> FillOutcome.Values(listOf(fields.ids[0] to AutofillValue.forText(code)))
        code.length -> FillOutcome.Values(fields.ids.zip(code.map { AutofillValue.forText(it.toString()) }))
        else -> FillOutcome.Empty(FillEmptyReason.OtpLengthMismatch)
    }
}
