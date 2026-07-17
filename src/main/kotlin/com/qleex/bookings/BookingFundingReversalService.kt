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
        reverseGiftCardAndPackage(booking, cancelledBy, isLate, paymentAction)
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
        val giftCardOrPackageForfeited = reverseGiftCardAndPackage(booking, cancelledBy, isLate, paymentAction)
        val promoOutcome = reversePromo(booking, paymentAction, giftCardOrPackageForfeited)
        return CancellationFinancialResult(paymentAction, promoOutcome)
    }

    /**
     * Reverse gift-card balance / package session on cancellation, applying the master's
     * cancellation penalty to a CLIENT LATE cancel (every other cancellation — master, system,
     * non-late client — restores in full; the client is not being penalised).
     *
     * Why penalise at all: card-funded bookings forfeit their deposit on a client late cancel
     * ([PaymentService.resolvePaymentAction] → CaptureDeposit / RefundPartial), and the no-show
     * path ([BookingLifecycleCommandService.markNoShow]) never restores these rails. Without a
     * penalty here a client paying by gift card / package could late-cancel repeatedly for free
     * while a card client loses their deposit.
     *
     * Granularity (the fix for the "uneven double-penalty" review finding):
     *  - **Gift card**: forfeit the SAME fraction a card client loses — `depositPercentSnapshot`%
     *    of the amount the card covered — and restore the rest, rather than the whole amount. If a
     *    card DEPOSIT already levied that penalty (a mixed gift-card + card booking, detected via
     *    [paymentAction] being a penalty), the gift card is restored IN FULL so the same booking
     *    isn't penalised twice. A 0% master policy ⇒ full restore (no penalty), consistent with a
     *    card client who'd forfeit a 0% deposit.
     *  - **Package**: a session is indivisible (cannot forfeit a fraction), so a client late cancel
     *    forfeits the whole session — consistent with the no-show path, which also never restores it.
     *
     * @return true when funding was actually forfeited (a non-zero gift-card fraction, or a package
     *   session) — the caller uses this so the promo lifecycle treats the forfeiture as a penalty
     *   (consume), which [PaymentAction] alone can't reflect for these rails (no DEPOSIT Payment row).
     */
    private fun reverseGiftCardAndPackage(
        booking: Booking,
        cancelledBy: CancelledBy,
        isLate: Boolean,
        paymentAction: PaymentAction,
    ): Boolean {
        val clientLateCancel = cancelledBy == CancelledBy.CLIENT && isLate
        var forfeitedAny = false

        if (booking.giftCardAmountKopecks > 0) {
            booking.giftCard?.id?.let { giftCardId ->
                val restoreKopecks = when {
                    // Not a client late cancel → no penalty, restore everything.
                    !clientLateCancel -> booking.giftCardAmountKopecks
                    // Mixed gift-card + card: the card DEPOSIT already took the cancellation penalty
                    // (deposit % of the price) — restore the gift card in full to avoid double-penalising.
                    isPaymentPenalty(paymentAction) -> booking.giftCardAmountKopecks
                    // Gift-card-only: the gift card bears the master's cancellation fee. Forfeit
                    // depositPercent% of what it covered (floored — rounding favours the client), restore the rest.
                    else ->
                        booking.giftCardAmountKopecks -
                            booking.giftCardAmountKopecks * booking.depositPercentSnapshot / 100
                }
                if (restoreKopecks < booking.giftCardAmountKopecks) forfeitedAny = true
                if (restoreKopecks > 0) giftCardService.restoreBalance(giftCardId, restoreKopecks)
            }
        }

        booking.clientPackage?.id?.let { packageId ->
            if (clientLateCancel) {
                forfeitedAny = true // indivisible session forfeited as the penalty
            } else {
                packageService.restoreSession(packageId)
            }
        }
        return forfeitedAny
    }

    private fun reversePromo(
        booking: Booking,
        paymentAction: PaymentAction,
        giftCardOrPackageForfeited: Boolean,
    ): String? {
        if (booking.promoCode == null) return null
        // A forfeited gift-card / package is a real penalty even though it produces no penalty
        // PaymentAction (those rails have no DEPOSIT Payment row) — consume the promo, else a client
        // could late-cancel a gift-card + promo booking, forfeit funding, yet get the promo back.
        return if (isPaymentPenalty(paymentAction) || giftCardOrPackageForfeited) {
            promoCodeService.markConsumed(booking.id!!)
            "CONSUMED"
        } else {
            promoCodeService.returnOnCancel(booking.id!!, paymentAction::class.simpleName)
            "RETURNED"
        }
    }

    /** A penalty [PaymentAction] captured/kept money from the client (vs a full refund / no-op). */
    private fun isPaymentPenalty(paymentAction: PaymentAction): Boolean = when (paymentAction) {
        is PaymentAction.CaptureDeposit, is PaymentAction.RefundPartial, is PaymentAction.CaptureFull -> true
        is PaymentAction.VoidAuth, is PaymentAction.RefundFull, PaymentAction.NoAction -> false
    }
}
