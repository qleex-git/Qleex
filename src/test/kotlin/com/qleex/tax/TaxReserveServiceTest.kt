package com.qleex.tax

import com.qleex.bookings.repository.BookingRepository
import com.qleex.fixtures.MasterTestFixtures
import com.qleex.masters.entity.MasterProfile
import com.qleex.masters.repository.MasterProfileRepository
import com.qleex.testUser
import com.qleex.users.enums.Role
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.argThat
import org.mockito.kotlin.mock
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import java.math.BigDecimal
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.Optional
import java.util.UUID

class TaxReserveServiceTest {

    private val masterProfileRepository: MasterProfileRepository = mock()
    private val taxProfileRepository: TaxProfileRepository = mock()
    private val bookingRepository: BookingRepository = mock()

    private val masterUserId = UUID.fromString("00000000-0000-0000-0000-000000000002")
    private val masterId = UUID.fromString("00000000-0000-0000-0000-000000000010")
    private val zone = ZoneId.of("Europe/Moscow")
    // 2026-06-15 in Moscow.
    private val clock = Clock.fixed(Instant.parse("2026-06-15T09:00:00Z"), ZoneOffset.UTC)

    private val masterUser = testUser(id = masterUserId, role = Role.MASTER)
    private lateinit var master: MasterProfile
    private lateinit var service: TaxReserveService

    @BeforeEach
    fun setUp() {
        master = MasterTestFixtures.masterProfile(user = masterUser, timezone = "Europe/Moscow", id = masterId).apply {
            platformFeePercent = BigDecimal.ZERO
        }
        service = TaxReserveService(masterProfileRepository, taxProfileRepository, bookingRepository, clock)
        whenever(masterProfileRepository.findByUserId(masterUserId)).thenReturn(master)
        whenever(taxProfileRepository.findById(masterId)).thenReturn(Optional.empty())
    }

    /** Stub the two income reads by their exact period boundaries (also validates the date math). */
    private fun stubIncome(monthRubles: Long, ytdRubles: Long) {
        val today = LocalDate.of(2026, 6, 15)
        val monthStart = today.withDayOfMonth(1).atStartOfDay(zone).toInstant()
        val monthEnd = today.withDayOfMonth(1).plusMonths(1).atStartOfDay(zone).toInstant()
        val yearStart = today.withDayOfYear(1).atStartOfDay(zone).toInstant()
        val yearEnd = today.withDayOfYear(1).plusYears(1).atStartOfDay(zone).toInstant()
        whenever(bookingRepository.sumCompletedNetRevenueByMasterBetween(masterId, monthStart, monthEnd)).thenReturn(monthRubles * 100)
        whenever(bookingRepository.sumCompletedNetRevenueByMasterBetween(masterId, yearStart, yearEnd)).thenReturn(ytdRubles * 100)
    }

    private fun profile(npd: Boolean = true, deductionRubles: Long? = null) =
        TaxProfile(masterId = masterId, npdEnabled = npd, deductionRemainingKopecks = deductionRubles?.let { it * 100 })

    @Test
    fun `4 percent when the deduction is exhausted (override 0)`() {
        whenever(taxProfileRepository.findById(masterId)).thenReturn(Optional.of(profile(deductionRubles = 0L)))
        stubIncome(monthRubles = 100_000L, ytdRubles = 600_000L)

        val r = service.getReserve(masterUser)

        assertEquals(4, r.effectiveRatePercent)
        assertEquals(4_000L, r.currentMonthReserveRubles) // 100 000 × 4%
        assertEquals(100_000L, r.currentMonthIncomeRubles)
        assertTrue(r.npdEnabled)
    }

    @Test
    fun `3 percent while the deduction still applies (override 10000)`() {
        whenever(taxProfileRepository.findById(masterId)).thenReturn(Optional.of(profile(deductionRubles = 10_000L)))
        stubIncome(monthRubles = 100_000L, ytdRubles = 100_000L)

        val r = service.getReserve(masterUser)

        assertEquals(3, r.effectiveRatePercent)
        assertEquals(3_000L, r.currentMonthReserveRubles) // 4 000 − 1 000 bonus
        assertEquals(10_000L, r.deductionRemainingRubles) // override shown unchanged on read (authoritative)
    }

    @Test
    fun `partial deduction depletion (override 500 rubles left)`() {
        whenever(taxProfileRepository.findById(masterId)).thenReturn(Optional.of(profile(deductionRubles = 500L)))
        stubIncome(monthRubles = 100_000L, ytdRubles = 100_000L)

        val r = service.getReserve(masterUser)

        // 4 000 full tax − min(1 000 potential bonus, 500 remaining) = 3 500
        assertEquals(3_500L, r.currentMonthReserveRubles)
    }

    @Test
    fun `auto-derives the deduction from YTD income when not overridden`() {
        // YTD 1 500 000 ₽ → 1% = 15 000 ₽ > 10 000 bonus → exhausted → 4%.
        stubIncome(monthRubles = 100_000L, ytdRubles = 1_500_000L)

        val r = service.getReserve(masterUser)

        assertEquals(0L, r.deductionRemainingRubles)
        assertEquals(4, r.effectiveRatePercent)
        assertEquals(4_000L, r.currentMonthReserveRubles)
    }

    @Test
    fun `auto-derived deduction still partly available for a low earner`() {
        // YTD 200 000 ₽ → 1% = 2 000 consumed → 8 000 remains → 3%.
        stubIncome(monthRubles = 50_000L, ytdRubles = 200_000L)

        val r = service.getReserve(masterUser)

        assertEquals(8_000L, r.deductionRemainingRubles)
        assertEquals(3, r.effectiveRatePercent)
        assertEquals(1_500L, r.currentMonthReserveRubles) // 50 000 × 3%
    }

    @Test
    fun `income-less month owes nothing`() {
        stubIncome(monthRubles = 0L, ytdRubles = 300_000L)

        val r = service.getReserve(masterUser)

        assertEquals(0L, r.currentMonthReserveRubles)
        assertEquals(0L, r.currentMonthIncomeRubles)
        assertEquals(4, r.effectiveRatePercent) // no income this month → headline rate, not 3
    }

    @Test
    fun `tracks the 2,4M ceiling and flags an overrun`() {
        stubIncome(monthRubles = 100_000L, ytdRubles = 1_200_000L)
        assertEquals(50, service.getReserve(masterUser).ceilingUsedPercent)
        assertFalse(service.getReserve(masterUser).overCeiling)

        stubIncome(monthRubles = 100_000L, ytdRubles = 2_500_000L)
        val over = service.getReserve(masterUser)
        assertEquals(100, over.ceilingUsedPercent) // clamped
        assertTrue(over.overCeiling)
        assertEquals(2_400_000L, over.annualCeilingRubles)
    }

    @Test
    fun `next payment deadline is the 28th of next month`() {
        stubIncome(monthRubles = 10_000L, ytdRubles = 10_000L)
        assertEquals(LocalDate.of(2026, 7, 28), service.getReserve(masterUser).nextPaymentDeadline)
    }

    @Test
    fun `npdEnabled is false when the master has no tax profile`() {
        stubIncome(monthRubles = 50_000L, ytdRubles = 50_000L)
        assertFalse(service.getReserve(masterUser).npdEnabled)
    }

    @Test
    fun `updateSettings creates a profile and toggles NPD on`() {
        whenever(taxProfileRepository.save(any<TaxProfile>())).thenAnswer { it.arguments[0] }
        stubIncome(monthRubles = 50_000L, ytdRubles = 50_000L)

        val r = service.updateSettings(masterUser, UpdateTaxSettingsDto(npdEnabled = true))

        assertTrue(r.npdEnabled)
        verify(taxProfileRepository).save(argThat { npdEnabled })
    }
}
