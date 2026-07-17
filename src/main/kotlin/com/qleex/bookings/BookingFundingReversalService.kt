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
        reverseGiftCardAndPackage(booking, cancelledBy, isLate)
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
        val giftCardOrPackageForfeited = reverseGiftCardAndPackage(booking, cancelledBy, isLate)
        val promoOutcome = reversePromo(booking, paymentAction, giftCardOrPackageForfeited)
        return CancellationFinancialResult(paymentAction, promoOutcome)
    }

    /**
     * Restore gift-card balance / package session on cancellation — UNLESS the client
     * is late-cancelling, in which case the funding is forfeited as the cancellation
     * penalty.
     *
     * Why the gate: card-funded bookings forfeit their deposit on a client late cancel
     * (see [PaymentService.resolvePaymentAction] → CaptureDeposit / RefundPartial), and
     * the no-show path ([BookingLifecycleCommandService.markNoShow]) already forfeits
     * gift-card / package funding by never restoring it. Without this gate a client
     * paying by gift card or package could late-cancel (or repeatedly late-cancel) with
     * zero penalty while a card-paying client loses their deposit — a real "cancel for
     * free" hole on two of the four funding rails. Forfeiting the whole gift-card amount /
     * package session on a late cancel keeps late-cancel and no-show consistent for these
     * indivisible rails (a package session cannot be split into a deposit fraction).
     *
     * All other cancellations — master cancel, system cancel, and non-late client
     * cancel — restore in full (the client is not being penalised). Note [isLate] is only
     * ever set true for a CLIENT cancellation upstream, but the [cancelledBy] guard makes
     * the intent explicit and robust to future callers.
     *
     * For a mixed [BookingFunding.GiftCardPlusCard] booking (gift card + a card DEPOSIT)
     * the card portion is penalised proportionally by [PaymentService] (deposit fraction)
     * while the gift-card portion is forfeited in full here — the same asymmetry the
     * no-show path already produces. Reachable only once `app.payments.enabled` turns the
     * card rail on; revisit the forfeit granularity (whole vs deposit-fraction) then.
     *
     * @return true when a gift-card / package funding was actually forfeited (there was
     *   funding AND this is a client late cancel) — the caller uses this so the promo
     *   lifecycle treats the forfeiture as a penalty (consume), which the [PaymentAction]
     *   alone can't reflect for these rails (they never create a DEPOSIT Payment row).
     */
    private fun reverseGiftCardAndPackage(booking: Booking, cancelledBy: CancelledBy, isLate: Boolean): Boolean {
        val forfeit = cancelledBy == CancelledBy.CLIENT && isLate
        if (forfeit) {
            return booking.giftCardAmountKopecks > 0 || booking.clientPackage != null
        }

        // Gift card reversal (restore on non-penalty cancellations)
        if (booking.giftCardAmountKopecks > 0) {
            booking.giftCard?.id?.let { giftCardId ->
                giftCardService.restoreBalance(giftCardId, booking.giftCardAmountKopecks)
            }
        }

        // Package session reversal (restore on non-penalty cancellations)
        booking.clientPackage?.id?.let { packageId ->
            packageService.restoreSession(packageId)
        }
        return false
    }

    private fun reversePromo(
        booking: Booking,
        paymentAction: PaymentAction,
        giftCardOrPackageForfeited: Boolean,
    ): String? {
        if (booking.promoCode == null) return null
        val paymentPenalty = when (paymentAction) {
            is PaymentAction.CaptureDeposit, is PaymentAction.RefundPartial, is PaymentAction.CaptureFull -> true
            is PaymentAction.VoidAuth, is PaymentAction.RefundFull, PaymentAction.NoAction -> false
        }
        // A forfeited gift-card / package is a real penalty even though it produces no
        // penalty PaymentAction (those rails have no DEPOSIT Payment row) — consume the
        // promo, else a client could late-cancel a gift-card + promo booking, forfeit the
        // gift card, yet get the promo back to reuse.
        return if (paymentPenalty || giftCardOrPackageForfeited) {
            promoCodeService.markConsumed(booking.id!!)
            "CONSUMED"
        } else {
            promoCodeService.returnOnCancel(booking.id!!, paymentAction::class.simpleName)
            "RETURNED"
        }
    }
}
