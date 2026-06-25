package com.qleex.payments

import com.qleex.bookings.entity.Booking
import com.qleex.bookings.enums.BookingStatus
import com.qleex.fixtures.MasterTestFixtures
import com.qleex.fixtures.TestIdHelper
import com.qleex.masters.entity.MasterProfile
import com.qleex.masters.entity.MasterService
import com.qleex.payments.entity.Payment
import com.qleex.payments.enums.PaymentStatus
import com.qleex.testUser
import com.qleex.users.enums.Role
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import java.math.BigDecimal
import java.time.Instant
import java.util.UUID

/**
 * Money-critical unit tests for [PaymentFeeCalculator] (pure object).
 *
 * Mirrors the fixture style of PaymentServiceTest: MasterTestFixtures + TestIdHelper,
 * BigDecimal fee snapshots, deterministic UUIDs.
 */
class PaymentFeeCalculatorTest {

    private val masterUserId = UUID.fromString("00000000-0000-0000-0000-000000000002")
    private val masterId = UUID.fromString("00000000-0000-0000-0000-000000000010")
    private val serviceId = UUID.fromString("00000000-0000-0000-0000-000000000020")
    private val bookingId = UUID.fromString("00000000-0000-0000-0000-000000000040")
    private val paymentId = UUID.fromString("00000000-0000-0000-0000-000000000060")

    private val clientUser = testUser(role = Role.CLIENT)
    private val masterUser = testUser(id = masterUserId, role = Role.MASTER)

    private fun masterProfile(): MasterProfile =
        MasterTestFixtures.masterProfile(user = masterUser, timezone = "Europe/Moscow", id = masterId)

    private fun masterService(priceKopecks: Long): MasterService =
        MasterTestFixtures.masterService(master = masterProfile(), priceKopecks = priceKopecks, id = serviceId)

    /**
     * Build a booking with explicit servicePrice snapshot + discount. Both are
     * read directly by [PaymentFeeCalculator]:
     *  - servicePriceSnapshotKopecks is a ctor `val`
     *  - discountAmountKopecks is a `var` (set after construction)
     */
    private fun bookingWith(
        servicePriceKopecks: Long,
        discountKopecks: Long,
    ): Booking {
        val service = masterService(servicePriceKopecks)
        val booking = Booking(
            client = clientUser,
            master = service.master,
            service = service,
            startsAt = Instant.parse("2025-06-01T10:00:00Z"),
            endsAt = Instant.parse("2025-06-01T11:00:00Z"),
            status = BookingStatus.PENDING,
            servicePriceSnapshotKopecks = servicePriceKopecks,
            depositPercentSnapshot = 20,
        )
        booking.discountAmountKopecks = discountKopecks
        TestIdHelper.setId(booking, bookingId)
        return booking
    }

    private fun paymentFor(
        booking: Booking,
        amountKopecks: Long,
        feePercent: BigDecimal,
    ): Payment {
        val payment = Payment(
            booking = booking,
            amountKopecks = amountKopecks,
            status = PaymentStatus.CAPTURED,
            platformFeePercentSnapshot = feePercent,
        )
        TestIdHelper.setId(payment, paymentId)
        return payment
    }

    // --- No promo: fee = amount × pct/100 HALF_UP ---

    @Test
    fun `no promo - fee is amount times pct, masterPayout is remainder, platformFee equals fee`() {
        // amount 100000, pct 10% → fee 10000, payout 90000
        val booking = bookingWith(servicePriceKopecks = 100000, discountKopecks = 0)
        val payment = paymentFor(booking, amountKopecks = 100000, feePercent = BigDecimal("10.00"))

        PaymentFeeCalculator.calculateAndSaveFeeForAmount(payment, 100000)

        assertEquals(10000L, payment.platformFeeKopecks)
        assertEquals(90000L, payment.masterPayoutKopecks)
        // platformFee == fee (non-promo branch)
        assertEquals(payment.platformFeeKopecks, 100000 - payment.masterPayoutKopecks)
    }

    @Test
    fun `no promo - zero fee percent yields full payout and zero platform fee`() {
        val booking = bookingWith(servicePriceKopecks = 100000, discountKopecks = 0)
        val payment = paymentFor(booking, amountKopecks = 100000, feePercent = BigDecimal.ZERO)

        PaymentFeeCalculator.calculateAndSaveFeeForAmount(payment, 100000)

        assertEquals(0L, payment.platformFeeKopecks)
        assertEquals(100000L, payment.masterPayoutKopecks)
    }

    // --- Promo: the KDoc worked example → NEGATIVE platform fee (subsidy) ---

    @Test
    fun `promo KDoc example - negative platform fee subsidy`() {
        // KDoc: service 200000 kop, discount 40000, charged 160000, pct 10%
        //   masterFee = 10% of 200000 = 20000
        //   masterPayout = 200000 - 20000 = 180000
        //   platformFee = charged(160000) - payout(180000) = -20000  (subsidy)
        val booking = bookingWith(servicePriceKopecks = 200000, discountKopecks = 40000)
        val payment = paymentFor(booking, amountKopecks = 160000, feePercent = BigDecimal("10.00"))

        PaymentFeeCalculator.calculateAndSaveFeeForAmount(payment, 160000)

        assertEquals(180000L, payment.masterPayoutKopecks)
        // Explicit assertion of the NEGATIVE subsidy value
        assertEquals(-20000L, payment.platformFeeKopecks)
    }

    @Test
    fun `promo masterPayout uses full service price not charged amount`() {
        // Same example: payout is derived from full undiscounted service price.
        val booking = bookingWith(servicePriceKopecks = 200000, discountKopecks = 40000)
        val payment = paymentFor(booking, amountKopecks = 160000, feePercent = BigDecimal("10.00"))

        PaymentFeeCalculator.calculateAndSaveFeeForAmount(payment, 160000)

        // payout = fullPrice(200000) - masterFee(20000) = 180000 (NOT charged-based)
        assertEquals(180000L, payment.masterPayoutKopecks)
    }

    // --- HALF_UP rounding on a non-divisible case ---

    @Test
    fun `no promo - HALF_UP rounding rounds 12345 at 10 percent up to 1235`() {
        // 12345 * 10 / 100 = 1234.5 → HALF_UP → 1235
        val booking = bookingWith(servicePriceKopecks = 12345, discountKopecks = 0)
        val payment = paymentFor(booking, amountKopecks = 12345, feePercent = BigDecimal("10.00"))

        PaymentFeeCalculator.calculateAndSaveFeeForAmount(payment, 12345)

        assertEquals(1235L, payment.platformFeeKopecks)
        assertEquals(12345 - 1235L, payment.masterPayoutKopecks) // 11110
    }

    // --- require() range guard ---

    @Test
    fun `throws IllegalArgumentException when platformFeePercentSnapshot is negative`() {
        val booking = bookingWith(servicePriceKopecks = 100000, discountKopecks = 0)
        val payment = paymentFor(booking, amountKopecks = 100000, feePercent = BigDecimal("-1.00"))

        assertThrows(IllegalArgumentException::class.java) {
            PaymentFeeCalculator.calculateAndSaveFeeForAmount(payment, 100000)
        }
    }

    @Test
    fun `throws IllegalArgumentException when platformFeePercentSnapshot exceeds 100`() {
        val booking = bookingWith(servicePriceKopecks = 100000, discountKopecks = 0)
        val payment = paymentFor(booking, amountKopecks = 100000, feePercent = BigDecimal("100.01"))

        assertThrows(IllegalArgumentException::class.java) {
            PaymentFeeCalculator.calculateAndSaveFeeForAmount(payment, 100000)
        }
    }

    @Test
    fun `accepts exactly 100 percent platform fee`() {
        val booking = bookingWith(servicePriceKopecks = 100000, discountKopecks = 0)
        val payment = paymentFor(booking, amountKopecks = 100000, feePercent = BigDecimal("100.00"))

        PaymentFeeCalculator.calculateAndSaveFeeForAmount(payment, 100000)

        assertEquals(100000L, payment.platformFeeKopecks)
        assertEquals(0L, payment.masterPayoutKopecks)
    }

    // --- calculateAndSaveFee(payment) uses payment.amountKopecks ---

    @Test
    fun `calculateAndSaveFee uses payment amountKopecks as the basis`() {
        // amount on the payment is 50000 (NOT the service price 100000);
        // calculateAndSaveFee must compute the fee off amountKopecks.
        val booking = bookingWith(servicePriceKopecks = 100000, discountKopecks = 0)
        val payment = paymentFor(booking, amountKopecks = 50000, feePercent = BigDecimal("10.00"))

        PaymentFeeCalculator.calculateAndSaveFee(payment)

        // 10% of 50000 = 5000
        assertEquals(5000L, payment.platformFeeKopecks)
        assertEquals(45000L, payment.masterPayoutKopecks)
    }
}
