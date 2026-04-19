package com.qleex.payments

import com.qleex.payments.entity.Payment
import java.math.BigDecimal
import java.math.RoundingMode

/**
 * Stateless fee calculation for payments.
 *
 * PROMO BOOKING FEE LOGIC:
 * Master payout = servicePrice - fee(servicePrice)  [always full price]
 * Payment amount = servicePrice - discount           [discounted charge]
 * Platform fee = paymentAmount - masterPayout         [CAN BE NEGATIVE = subsidy]
 *
 * Example: service 2000₽, promo 400₽, commission 10%
 *   Charged: 1600₽, Master: 1800₽, Platform: -200₽ (subsidy)
 *
 * DOWNSTREAM IMPACT (negative platformFeeKopecks):
 * - PayoutService: copies platformFeeKopecks → payout shows negative fee (correct: subsidy)
 * - PayoutDto/EarningsDto: display negative fee (admin sees platform subsidy)
 * - PaymentDto: shows negative platformFeeKopecks
 * - Analytics: SUM(platformFeeKopecks) includes negative → reduces total revenue (correct)
 * All downstream code uses masterPayoutKopecks (always positive) for actual payouts.
 * No code assumes platformFeeKopecks >= 0.
 */
object PaymentFeeCalculator {

    fun calculateAndSaveFee(payment: Payment) {
        calculateAndSaveFeeForAmount(payment, payment.amountKopecks)
    }

    fun calculateAndSaveFeeForAmount(payment: Payment, amountKopecks: Long) {
        // Use snapshot captured at booking time — not current master profile value
        val feePercent = payment.platformFeePercentSnapshot
        require(feePercent >= BigDecimal.ZERO && feePercent <= BigDecimal(100)) {
            "platformFeePercentSnapshot out of range: $feePercent"
        }

        val booking = payment.booking
        val hasPromoDiscount = booking.discountAmountKopecks > 0

        if (hasPromoDiscount) {
            // Master always gets payout based on full service price (undiscounted)
            val fullServicePrice = booking.servicePriceSnapshotKopecks.toLong()
            val masterFee = BigDecimal(fullServicePrice)
                .multiply(feePercent)
                .divide(BigDecimal(100), 0, RoundingMode.HALF_UP)
                .toLong()
            payment.masterPayoutKopecks = fullServicePrice - masterFee
            // Platform fee = charged amount - master payout (can be negative = subsidy)
            payment.platformFeeKopecks = amountKopecks - payment.masterPayoutKopecks
        } else {
            val fee = BigDecimal(amountKopecks)
                .multiply(feePercent)
                .divide(BigDecimal(100), 0, RoundingMode.HALF_UP)
                .toLong()
            payment.platformFeeKopecks = fee
            payment.masterPayoutKopecks = amountKopecks - fee
        }
    }
}
