package com.qleex.notifications.contact

/**
 * Phone/email mask used in admin CSV exports, booking-detail views, and
 * notification preference responses. Matches `AuthService.maskIdentifier`
 * on the audit-log path — same PII minimisation rationale.
 *
 * Previously `maskPhone` kept the last 4 digits ("+7***1234") so a master
 * could re-identify a client by their phone number in the salon CSV. That
 * broke 152-FZ PII minimisation: the last 4 digits of an MSISDN are enough
 * to correlate against a known contact. Masters already see the client
 * name alongside every phone occurrence, so the phone column does not need
 * to carry identifying suffix digits.
 */
object PiiMasker {
    fun maskEmail(email: String): String {
        val parts = email.split("@")
        if (parts.size != 2) return "***"
        val local = parts[0]
        val masked = if (local.length <= 2) "***" else "${local.first()}***"
        return "$masked@${parts[1]}"
    }

    fun maskPhone(phone: String): String {
        if (phone.length < 2) return "***"
        // "+7***" for canonical RU numbers; generic `take(2) + "***"` for
        // everything else (captures the "+<country-code-first-digit>" prefix
        // without any subscriber-identifying suffix).
        return "${phone.take(2)}***"
    }

    fun maskRecipient(recipient: String): String =
        if (recipient.contains("@")) maskEmail(recipient) else maskPhone(recipient)
}
