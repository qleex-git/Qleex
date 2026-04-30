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
        val KNOWN_STATUSES = setOf(
            "NEW", "FORM_SHOWED", "AUTHORIZING", "3DS_CHECKING", "3DS_CHECKED",
            "AUTHORIZED", "CONFIRMING", "CONFIRMED",
            "CANCELED", "REVERSED", "REVERSING",
            "REJECTED", "AUTH_FAIL", "DEADLINE_EXPIRED",
            "REFUNDED", "REFUNDING",
            "PARTIAL_REFUNDED", "PARTIAL_REVERSED",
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
        "REJECTED", "AUTH_FAIL", "DEADLINE_EXPIRED" -> "tbank.canceled"
        "REFUNDED" -> "tbank.refunded"
        "PARTIAL_REFUNDED", "PARTIAL_REVERSED" -> "tbank.partial_refunded"
        in KNOWN_STATUSES -> "tbank.${rawStatus.lowercase()}"
        else -> {
            log.warn("Unknown T-Bank status received: {}", rawStatus)
            meterRegistry.counter("webhook.unknown_tbank_status").increment()
            "tbank.unknown"
        }
    }
}
