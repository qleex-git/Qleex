package com.qleex.integration

import com.qleex.bookings.BookingService
import com.qleex.bookings.dto.CreateBookingDto
import com.qleex.bookings.repository.BookingRepository
import com.qleex.payments.entity.Payment
import com.qleex.payments.enums.PaymentRole
import com.qleex.payments.enums.PaymentStatus
import com.qleex.payments.repository.PaymentRepository
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.TemporalAdjusters
import java.util.UUID

/**
 * M3 — validates the earnings SUM aggregate against real Postgres. The unit tests
 * (PaymentServiceTest) mock this projection, so they can't catch a malformed JPQL, a
 * broken interface-projection alias→getter mapping, a wrong role/status filter, or a
 * COALESCE that returns null on an empty window. These tests exercise all of those.
 */
class PaymentEarningsAggregateIntegrationTest : AbstractIntegrationTest() {

    @Autowired lateinit var paymentRepository: PaymentRepository

    @Autowired lateinit var bookingService: BookingService

    @Autowired lateinit var bookingRepository: BookingRepository

    private fun futureMonday10am(): Instant =
        LocalDate.now().plusWeeks(2)
            .with(TemporalAdjusters.nextOrSame(DayOfWeek.MONDAY))
            .atTime(10, 0).atZone(ZoneId.of("Europe/Moscow")).toInstant()

    @Test
    fun `sumCapturedDepositSettlement returns non-null zeros on an empty window`() {
        val result = paymentRepository.sumCapturedDepositSettlement(
            UUID.randomUUID(),
            Instant.parse("2026-01-01T00:00:00Z"),
            Instant.parse("2026-02-01T00:00:00Z"),
        )

        // COALESCE(SUM(...), 0L) must yield a mapped projection, not null / not an NPE.
        assertEquals(0L, result.getFeeKopecks())
        assertEquals(0L, result.getPayoutKopecks())
    }

    @Test
    fun `sumCapturedDepositSettlement sums only CAPTURED DEPOSITs and maps fee vs payout correctly`() {
        val setup = setupMasterWithSchedule()
        val bookingDto = bookingService.createBooking(
            setup.clientUser,
            CreateBookingDto(masterId = setup.masterId, serviceId = setup.serviceId, startsAt = futureMonday10am()),
        )
        val booking = bookingRepository.findById(bookingDto.id).orElseThrow()

        // Counted: CAPTURED DEPOSIT with DISTINCT fee vs payout — so a swapped
        // feeKopecks/payoutKopecks alias→getter mapping would fail the assertion.
        paymentRepository.save(
            Payment(booking = booking, amountKopecks = 10_000, status = PaymentStatus.CAPTURED, role = PaymentRole.DEPOSIT)
                .apply { platformFeeKopecks = 1_000; masterPayoutKopecks = 9_000 },
        )
        // Excluded by role: a CAPTURED TIP must not contribute to the DEPOSIT settlement.
        paymentRepository.save(
            Payment(booking = booking, amountKopecks = 3_000, status = PaymentStatus.CAPTURED, role = PaymentRole.TIP)
                .apply { platformFeeKopecks = 500; masterPayoutKopecks = 2_500 },
        )

        val from = Instant.now().minusSeconds(86_400)
        val to = Instant.now().plusSeconds(86_400)
        val result = paymentRepository.sumCapturedDepositSettlement(setup.masterId, from, to)

        assertEquals(1_000L, result.getFeeKopecks())
        assertEquals(9_000L, result.getPayoutKopecks())
    }
}
