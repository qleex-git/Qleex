package com.qleex.integration

import com.qleex.bookings.entity.Booking
import com.qleex.bookings.enums.BookingStatus
import com.qleex.bookings.repository.BookingRepository
import com.qleex.tax.TaxReserveService
import com.qleex.tax.UpdateTaxSettingsDto
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.test.context.TestPropertySource
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import java.util.UUID

/**
 * Real-Postgres validation of «Налоговая копилка» (#6): the V55 table applies, the НПД-base JPQL
 * (`sumCompletedNetRevenueByMasterBetween`) sums only COMPLETED bookings, and the reserve estimate
 * round-trips end-to-end. Flag on via @TestPropertySource; the rule matrix is in TaxReserveServiceTest.
 */
@TestPropertySource(properties = ["app.tax.enabled=true"])
class TaxReserveIntegrationTest : AbstractIntegrationTest() {

    @Autowired lateinit var taxReserveService: TaxReserveService
    @Autowired lateinit var bookingRepository: BookingRepository

    private val moscow = ZoneId.of("Europe/Moscow")
    // 1st of the current month at noon Moscow — safely inside both the month and the year window.
    private val anchor: Instant = LocalDate.now(moscow).withDayOfMonth(1).atTime(12, 0).atZone(moscow).toInstant()

    private fun booking(setup: MasterSetup, startsAt: Instant, priceKopecks: Long, status: BookingStatus, number: Long): Booking {
        val master = masterProfileRepository.findById(setup.masterId).orElseThrow()
        val service = masterServiceRepository.findById(setup.serviceId).orElseThrow()
        return bookingRepository.save(
            Booking(
                client = setup.clientUser, master = master, service = service,
                startsAt = startsAt, endsAt = startsAt.plus(1, ChronoUnit.HOURS),
                status = status, servicePriceSnapshotKopecks = priceKopecks, bookingNumber = number,
            ),
        )
    }

    @Test
    fun `reserve sums COMPLETED income and applies the deduction (V55 + JPQL real-PG)`() {
        val setup = setupMasterWithSchedule()
        booking(setup, anchor, 100_000, BookingStatus.COMPLETED, 90_101) // 1000 ₽
        booking(setup, anchor.plus(1, ChronoUnit.DAYS), 150_000, BookingStatus.COMPLETED, 90_102) // 1500 ₽
        booking(setup, anchor.plus(2, ChronoUnit.DAYS), 999_999, BookingStatus.CANCELLED, 90_103) // ignored

        taxReserveService.updateSettings(setup.masterUser, UpdateTaxSettingsDto(npdEnabled = true))
        val r = taxReserveService.getReserve(setup.masterUser)

        assertTrue(r.npdEnabled)
        assertEquals(2500L, r.currentMonthIncomeRubles) // 1000 + 1500; CANCELLED not counted
        assertTrue(r.ytdIncomeRubles >= 2500L)
        // Low YTD → deduction still active → 3%: 2500 × 4% = 100 − min(25, ~9975) = 75.
        assertEquals(3, r.effectiveRatePercent)
        assertEquals(75L, r.currentMonthReserveRubles)
        assertEquals(LocalDate.now(moscow).withDayOfMonth(1).plusMonths(1).withDayOfMonth(28), r.nextPaymentDeadline)
    }

    @Test
    fun `a manual deduction override of zero forces the full 4 percent`() {
        val setup = setupMasterWithSchedule()
        booking(setup, anchor, 100_000, BookingStatus.COMPLETED, 90_201) // 1000 ₽

        taxReserveService.updateSettings(setup.masterUser, UpdateTaxSettingsDto(npdEnabled = true, deductionRemainingRubles = 0))
        val r = taxReserveService.getReserve(setup.masterUser)

        assertEquals(4, r.effectiveRatePercent)
        assertEquals(40L, r.currentMonthReserveRubles) // 1000 × 4%
        assertEquals(0L, r.deductionRemainingRubles)
    }
}
