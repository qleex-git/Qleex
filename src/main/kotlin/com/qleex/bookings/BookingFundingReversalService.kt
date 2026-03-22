package com.qleex.bookings

import com.qleex.bookings.entity.Booking
import com.qleex.bookings.enums.CancelledBy
import com.qleex.giftcards.GiftCardService
import com.qleex.packages.PackageService
import com.qleex.payments.PaymentAction
import com.qleex.payments.PaymentService
import org.springframework.stereotype.Component
import org.springframework.transaction.annotation.Transactional

@Component
class BookingFundingReversalService(
    private val giftCardService: GiftCardService,
    private val packageService: PackageService,
    private val paymentService: PaymentService,
) {
    /**
     * Reverse funding for a cancelled booking.
     * Handles all sources: gift card balance, package session, standard payment.
     * The standard payment reversal (void/refund/capture) is delegated to PaymentService
     * which already handles late vs non-late logic.
     */
    @Transactional
    fun reverse(booking: Booking, cancelledBy: CancelledBy, isLate: Boolean) {
        // Standard payment reversal (existing logic — handles late/non-late)
        val paymentAction = paymentService.resolvePaymentAction(booking, cancelledBy, isLate)
        paymentService.executePaymentAction(booking.id!!, paymentAction)

        // Gift card reversal (always restore on any cancellation)
        if (booking.giftCard != null && booking.giftCardAmountKopecks > 0) {
            giftCardService.restoreBalance(booking.giftCard!!.id!!, booking.giftCardAmountKopecks)
        }

        // Package session reversal (always restore on any cancellation)
        if (booking.clientPackage != null) {
            packageService.restoreSession(booking.clientPackage!!.id!!)
        }
    }
}
