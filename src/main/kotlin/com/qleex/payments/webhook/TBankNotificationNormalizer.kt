package com.qleex.payments.webhook

import io.micrometer.core.instrument.MeterRegistry
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Component

/**
 * Normalizes T-Bank flat JSON notification payload into [TBankNotificationPayload].
 */
@Component
class TBankNotificationNormalizer(
    private val meterRegistry: MeterRegistry,
) {

    private val log = LoggerFactory.getLogger(javaClass)

    companion object {
        // Mirrors TBankPaymentProviderPort.mapStatus comment block. ATTEMPTS_EXPIRED
        // added (Audit-2026-05-09 VB1 — terminal status when card-holder consumed
        // 3DS/CVV attempts; previously fell through to "tbank.unknown" + warn-counter).
        // PARTIAL_REVERSED removed (Audit-2026-05-09 — not in T-Bank's documented
        // status set per developer.tbank.ru/eacq/api; if it ever arrives, falls
        // through to "tbank.unknown" + warn-counter, which is the correct safety
        // net for an undocumented status rather than silent acceptance.)
        val KNOWN_STATUSES = setOf(
            "NEW", "FORM_SHOWED", "AUTHORIZING", "3DS_CHECKING", "3DS_CHECKED",
            "AUTHORIZED", "CONFIRMING", "CONFIRMED",
            "CANCELED", "REVERSED", "REVERSING",
            "REJECTED", "AUTH_FAIL", "DEADLINE_EXPIRED", "ATTEMPTS_EXPIRED",
            "REFUNDED", "REFUNDING",
            "PARTIAL_REFUNDED",
        )
    }

    fun normalize(fields: Map<String, Any?>): TBankNotificationPayload? {
        val terminalKey = fields["TerminalKey"]?.toString()
        val paymentId = fields["PaymentId"]
        val status = fields["Status"]?.toString()

        if (terminalKey == null || paymentId == null || status == null) {
            log.warn("T-Bank notification missing required fields: TerminalKey={}, PaymentId={}, Status={}", terminalKey, paymentId, status)
            return null
        }

        val paymentIdLong = when (paymentId) {
            is Number -> paymentId.toLong()
            is String -> paymentId.toLongOrNull()
            else -> null
        }

        if (paymentIdLong == null) {
            log.warn("T-Bank notification: invalid PaymentId={}", paymentId)
            return null
        }

        @Suppress("UNCHECKED_CAST")
        val data = (fields["Data"] as? Map<String, Any?>)
            ?.mapValues { it.value?.toString() ?: "" }

        return TBankNotificationPayload(
            terminalKey = terminalKey,
            orderId = fields["OrderId"]?.toString() ?: "",
            success = fields["Success"] as? Boolean ?: false,
            status = status,
            paymentId = paymentIdLong,
            errorCode = fields["ErrorCode"]?.toString() ?: "",
            amount = (fields["Amount"] as? Number)?.toLong() ?: 0L,
            cardId = (fields["CardId"] as? Number)?.toLong(),
            pan = fields["Pan"]?.toString(),
            expDate = fields["ExpDate"]?.toString(),
            rebillId = fields["RebillId"]?.toString(),
            token = fields["Token"]?.toString(),
            data = data,
        )
    }

    /**
     * Map T-Bank notification to internal event type for WebhookEvent storage.
     */
    fun mapEventType(rawStatus: String): String = when (rawStatus) {
        "AUTHORIZED" -> "tbank.authorized"
        "CONFIRMED" -> "tbank.confirmed"
        "CANCELED", "REVERSED", "REVERSING" -> "tbank.canceled"
        // ATTEMPTS_EXPIRED: terminal failure (3DS/CVV attempts exhausted) — must
        // route to tbank.canceled so WebhookProcessor sets Payment.status =
        // CANCELED and downstream Booking unblocks. Without this branch
        // ATTEMPTS_EXPIRED would not match any explicit case AND wasn't in
        // KNOWN_STATUSES → fell through to "tbank.unknown" (warn + counter)
        // and the booking sat in PENDING. Audit-2026-05-09 finding VB1.
        "REJECTED", "AUTH_FAIL", "DEADLINE_EXPIRED", "ATTEMPTS_EXPIRED" -> "tbank.canceled"
        "REFUNDED" -> "tbank.refunded"
        // PARTIAL_REVERSED removed — not in T-Bank's documented status set.
        // If T-Bank ever sends it, fall through to "tbank.unknown" (counter +
        // warn) — safer than silently treating it like PARTIAL_REFUNDED when
        // the semantics may differ. Audit-2026-05-09.
        "PARTIAL_REFUNDED" -> "tbank.partial_refunded"
        in KNOWN_STATUSES -> "tbank.${rawStatus.lowercase()}"
        else -> {
            log.warn("Unknown T-Bank status received: {}", rawStatus)
            meterRegistry.counter("webhook.unknown_tbank_status").increment()
            "tbank.unknown"
        }
    }
}
