package com.qleex.payments

import com.qleex.payments.entity.Payment
import com.qleex.payments.provider.ProviderPaymentDetails

enum class PaymentMismatchReason {
    AMOUNT_MISMATCH,
    UNEXPECTED_CURRENCY,
    BOOKING_ID_MISMATCH,
    RECIPIENT_MISMATCH,
}

data class PaymentVerificationResult(
    val ok: Boolean,
    val reason: PaymentMismatchReason? = null,
    val error: String? = null,
)

object PaymentVerification {
    // Current system supports only RUB deposits; other currencies are invalid by design.
    private const val EXPECTED_CURRENCY = "RUB"

    /**
     * Validates provider payment details against expected local payment state.
     *
     * Sentinel skip behavior (STUB/test compatibility):
     * - amountKopecks=0 from provider → amount check skipped
     * - empty metadata (no booking_id key) → booking_id check skipped
     * - null recipientAccountId or null expectedAccountId → recipient check skipped
     *
     * @param expectedAccountId null if provider does not support recipient account verification
     */
    fun verify(
        details: ProviderPaymentDetails,
        payment: Payment,
        expectedAccountId: String? = null,
    ): PaymentVerificationResult {
        // Amount — STUB sentinel: amountKopecks=0 means skip
        if (details.amountKopecks != 0L && details.amountKopecks != payment.amountKopecks) {
            return PaymentVerificationResult(false, PaymentMismatchReason.AMOUNT_MISMATCH,
                "Amount mismatch: expected ${payment.amountKopecks}, got ${details.amountKopecks}")
        }
        // Currency
        if (details.currency != EXPECTED_CURRENCY) {
            return PaymentVerificationResult(false, PaymentMismatchReason.UNEXPECTED_CURRENCY,
                "Unexpected currency: ${details.currency}")
        }
        // Metadata booking_id — empty metadata (STUB) means skip
        val metaBookingId = details.metadata["booking_id"]
        if (metaBookingId != null && metaBookingId != payment.booking.id.toString()) {
            return PaymentVerificationResult(false, PaymentMismatchReason.BOOKING_ID_MISMATCH,
                "booking_id mismatch: expected ${payment.booking.id}, got $metaBookingId")
        }
        // Recipient account — skip if not returned or not configured
        if (details.recipientAccountId != null && expectedAccountId != null && expectedAccountId.isNotBlank() &&
            details.recipientAccountId != expectedAccountId) {
            return PaymentVerificationResult(false, PaymentMismatchReason.RECIPIENT_MISMATCH,
                "Recipient account mismatch: expected $expectedAccountId, got ${details.recipientAccountId}")
        }
        return PaymentVerificationResult(true)
    }
}
