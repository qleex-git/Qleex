package com.qleex.bookings

import com.qleex.bookings.entity.Booking
import com.qleex.bookings.enums.CancelledBy
import com.qleex.giftcards.GiftCardService
import com.qleex.packages.PackageService
import com.qleex.payments.PaymentAction
import com.qleex.payments.PaymentService
import com.qleex.promo.PromoCodeService
import org.springframework.stereotype.Component
import org.springframework.transaction.annotation.Transactional

/**
 * Result of a full financial reversal on booking cancellation.
 * Contains the payment action taken and the promo outcome (if any).
 */
data class CancellationFinancialResult(
    val paymentAction: PaymentAction,
    val promoOutcome: String?,
)

@Component
class BookingFundingReversalService(
    private val giftCardService: GiftCardService,
    private val packageService: PackageService,
    private val paymentService: PaymentService,
    private val promoCodeService: PromoCodeService,
) {
    /**
     * Reverse funding for a cancelled booking.
     * Handles all sources: gift card balance, package session, standard payment.
     * The standard payment reversal (void/refund/capture) is delegated to PaymentService
     * which already handles late vs non-late logic.
     */
    @Transactional
    fun reverse(booking: Booking, cancelledBy: CancelledBy, isLate: Boolean) {
        val paymentAction = paymentService.resolvePaymentAction(booking, cancelledBy, isLate)
        paymentService.executePaymentAction(booking.id!!, paymentAction)
        reverseGiftCardAndPackage(booking)
    }

    /**
     * Full financial reversal including promo lifecycle.
     * Single entry point for all cancellation paths (user cancel, admin cancel, reschedule cancel).
     *
     * Promo lifecycle:
     *   - Full refund (VoidAuth, RefundFull, NoAction) → return promo usage (can be reused)
     *   - Penalty (CaptureDeposit, RefundPartial, CaptureFull) → consume promo usage (burned)
     */
    @Transactional
    fun reverseAll(booking: Booking, cancelledBy: CancelledBy, isLate: Boolean): CancellationFinancialResult {
        val paymentAction = paymentService.resolvePaymentAction(booking, cancelledBy, isLate)
        paymentService.executePaymentAction(booking.id!!, paymentAction)
        reverseGiftCardAndPackage(booking)
        val promoOutcome = reversePromo(booking, paymentAction)
        return CancellationFinancialResult(paymentAction, promoOutcome)
    }

    private fun reverseGiftCardAndPackage(booking: Booking) {
        // Gift card reversal (always restore on any cancellation)
        if (booking.giftCardAmountKopecks > 0) {
            booking.giftCard?.id?.let { giftCardId ->
                giftCardService.restoreBalance(giftCardId, booking.giftCardAmountKopecks)
            }
        }

        // Package session reversal (always restore on any cancellation)
        booking.clientPackage?.id?.let { packageId ->
            packageService.restoreSession(packageId)
        }
    }

    private fun reversePromo(booking: Booking, paymentAction: PaymentAction): String? {
        if (booking.promoCode == null) return null
        return when (paymentAction) {
            is PaymentAction.VoidAuth, is PaymentAction.RefundFull, PaymentAction.NoAction -> {
                promoCodeService.returnOnCancel(booking.id!!, paymentAction::class.simpleName)
                "RETURNED"
            }
            is PaymentAction.CaptureDeposit, is PaymentAction.RefundPartial, is PaymentAction.CaptureFull -> {
                promoCodeService.markConsumed(booking.id!!)
                "CONSUMED"
            }
        }
    }
}
