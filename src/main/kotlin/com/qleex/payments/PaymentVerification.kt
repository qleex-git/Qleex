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
     * Sentinel skip behavior (STUB-only):
     * - amountKopecks=0 from provider → amount check skipped (STUB only — F69)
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
        // F69: amount-0 skip is gated on `payment.provider == STUB`. The
        // previous unconditional `details.amountKopecks == 0L` skip would
        // silently bypass mismatch detection if a real T-Bank payment ever
        // returned `Amount=0` from `/v2/GetState` (provider misconfiguration
        // or interim state). For STUB tests the sentinel still applies.
        val isStub = payment.provider == com.qleex.payments.enums.PaymentProvider.STUB
        val amountSkippedByStub = isStub && details.amountKopecks == 0L
        if (!amountSkippedByStub && details.amountKopecks != payment.amountKopecks) {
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
