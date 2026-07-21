package com.qleex.retention

import com.qleex.bookings.repository.BookingRepository
import com.qleex.clientnotes.ClientCrmAssembler
import com.qleex.clientnotes.dto.VisitDateProjection
import com.qleex.masters.repository.MasterServiceRepository
import com.qleex.retention.dto.RebookCandidateProjection
import com.qleex.retention.enums.EligibilityResult
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.kotlin.any
import org.mockito.kotlin.eq
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import java.time.*
import java.time.temporal.ChronoUnit
import java.util.UUID

@ExtendWith(MockitoExtension::class)
class RebookEligibilityServiceTest {

    @Mock lateinit var bookingRepository: BookingRepository

    @Mock lateinit var crmAssembler: ClientCrmAssembler

    @Mock lateinit var masterServiceRepository: MasterServiceRepository

    private lateinit var service: RebookEligibilityService
    private lateinit var properties: RebookProperties

    private val clientId = UUID.randomUUID()
    private val masterId = UUID.randomUUID()
    private val serviceId = UUID.randomUUID()

    // Fixed clock at 14:00 Moscow (within quiet hours 10-20)
    private val fixedNow = Instant.parse("2026-03-22T11:00:00Z") // 14:00 Europe/Moscow
    private val clock = Clock.fixed(fixedNow, ZoneOffset.UTC)

    @BeforeEach
    fun setUp() {
        properties = RebookProperties()
        service = RebookEligibilityService(crmAssembler, bookingRepository, masterServiceRepository, properties, clock)
    }

    private fun candidate(lastVisitAt: Instant = fixedNow.minus(30, ChronoUnit.DAYS)): RebookCandidateProjection {
        return object : RebookCandidateProjection {
            override fun getClientId() = clientId
            override fun getClientName() = "Test"
            override fun getClientChatId() = 123L
            override fun getMasterId() = masterId
            override fun getMasterProfileId() = UUID.randomUUID()
            override fun getMasterDisplayName() = "Master"
            override fun getMasterSlug() = "master-slug"
            override fun getMasterTimezone() = "Europe/Moscow"
            override fun getLastServiceId() = serviceId
            override fun getLastServiceName() = "Haircut"
            override fun getLastServiceActive() = true
            override fun getLastVisitAt() = lastVisitAt
        }
    }

    private fun visitDates(vararg days: Long): List<VisitDateProjection> {
        return days.map { d ->
            val at = fixedNow.minus(d, ChronoUnit.DAYS)
            object : VisitDateProjection {
                override fun getClientId() = clientId
                override fun getStartsAt() = at
            }
        }
    }

    @Test
    fun `eligible when overdue enough`() {
        val c = candidate()
        val dates = visitDates(60, 40, 20) // avg interval ~20 days
        whenever(bookingRepository.findCompletedVisitDatesByClientIdsAndMaster(any(), eq(masterId)))
            .thenReturn(dates)
        whenever(crmAssembler.computeInterval(any())).thenReturn(20)
        whenever(crmAssembler.computePrediction(any(), eq(20)))
            .thenReturn(LocalDate.parse("2026-03-02")) // 20 days overdue
        whenever(crmAssembler.computeOverdue(any(), any())).thenReturn(20)

        val result = service.evaluate(c, emptySet())
        assertEquals(EligibilityResult.ELIGIBLE, result.result)
        assertEquals(20, result.overdueDays)
    }

    @Test
    fun `not overdue when below threshold`() {
        val c = candidate()
        val dates = visitDates(30, 15)
        whenever(bookingRepository.findCompletedVisitDatesByClientIdsAndMaster(any(), eq(masterId)))
            .thenReturn(dates)
        whenever(crmAssembler.computeInterval(any())).thenReturn(15)
        whenever(crmAssembler.computePrediction(any(), any()))
            .thenReturn(LocalDate.parse("2026-03-20"))
        whenever(crmAssembler.computeOverdue(any(), any())).thenReturn(2) // below threshold

        val result = service.evaluate(c, emptySet())
        assertEquals(EligibilityResult.NOT_OVERDUE, result.result)
    }

    @Test
    fun `insufficient history with single visit and no service cadence`() {
        // Neither an observed interval nor a declared service cadence → today's behaviour,
        // unchanged: INSUFFICIENT_HISTORY.
        val c = candidate()
        val dates = visitDates(30)
        whenever(bookingRepository.findCompletedVisitDatesByClientIdsAndMaster(any(), eq(masterId)))
            .thenReturn(dates)
        whenever(crmAssembler.computeInterval(any())).thenReturn(null) // < 2 visits
        whenever(masterServiceRepository.findRebookIntervalDaysById(eq(serviceId))).thenReturn(null)

        val result = service.evaluate(c, emptySet())
        assertEquals(EligibilityResult.INSUFFICIENT_HISTORY, result.result)
    }

    @Test
    fun `first-time client uses declared service cadence`() {
        val c = candidate()
        whenever(bookingRepository.findCompletedVisitDatesByClientIdsAndMaster(any(), eq(masterId)))
            .thenReturn(visitDates(30))
        whenever(crmAssembler.computeInterval(any())).thenReturn(null) // single visit
        whenever(masterServiceRepository.findRebookIntervalDaysById(eq(serviceId))).thenReturn(21)
        whenever(crmAssembler.computePrediction(any(), eq(21)))
            .thenReturn(LocalDate.parse("2026-03-13"))
        whenever(crmAssembler.computeOverdue(any(), any())).thenReturn(9)

        val result = service.evaluate(c, emptySet())
        assertEquals(EligibilityResult.ELIGIBLE, result.result)
        assertEquals(9, result.overdueDays)
    }

    @Test
    fun `observed interval wins over service cadence and cadence is never looked up`() {
        val c = candidate()
        whenever(bookingRepository.findCompletedVisitDatesByClientIdsAndMaster(any(), eq(masterId)))
            .thenReturn(visitDates(60, 40, 20))
        whenever(crmAssembler.computeInterval(any())).thenReturn(20)
        whenever(crmAssembler.computePrediction(any(), eq(20)))
            .thenReturn(LocalDate.parse("2026-03-02"))
        whenever(crmAssembler.computeOverdue(any(), any())).thenReturn(20)

        val result = service.evaluate(c, emptySet())
        assertEquals(EligibilityResult.ELIGIBLE, result.result)
        verify(masterServiceRepository, never()).findRebookIntervalDaysById(any())
    }

    @Test
    fun `first-time client unlocked by cadence still respects the daily cap`() {
        val c = candidate()
        val result = service.evaluate(c, setOf(clientId))
        assertEquals(EligibilityResult.DAILY_CAP_REACHED, result.result)
        // Cap short-circuits before any interval work at all.
        verify(masterServiceRepository, never()).findRebookIntervalDaysById(any())
    }

    @Test
    fun `first-time client unlocked by cadence still respects quiet hours`() {
        // 22:00 Moscow = 19:00 UTC — outside the 10..20 window.
        val lateNow = Instant.parse("2026-03-22T19:00:00Z")
        val lateService = RebookEligibilityService(
            crmAssembler, bookingRepository, masterServiceRepository, properties, Clock.fixed(lateNow, ZoneOffset.UTC),
        )
        val c = candidate(lastVisitAt = lateNow.minus(30, ChronoUnit.DAYS))

        whenever(bookingRepository.findCompletedVisitDatesByClientIdsAndMaster(any(), eq(masterId)))
            .thenReturn(visitDates(30))
        whenever(crmAssembler.computeInterval(any())).thenReturn(null)
        whenever(masterServiceRepository.findRebookIntervalDaysById(eq(serviceId))).thenReturn(21)
        whenever(crmAssembler.computePrediction(any(), eq(21)))
            .thenReturn(LocalDate.parse("2026-03-13"))
        whenever(crmAssembler.computeOverdue(any(), any())).thenReturn(9)

        val result = lateService.evaluate(c, emptySet())
        assertEquals(EligibilityResult.OUTSIDE_QUIET_HOURS, result.result)
    }

    @Test
    fun `first-time client unlocked by cadence still respects the overdue threshold`() {
        val c = candidate()
        whenever(bookingRepository.findCompletedVisitDatesByClientIdsAndMaster(any(), eq(masterId)))
            .thenReturn(visitDates(30))
        whenever(crmAssembler.computeInterval(any())).thenReturn(null)
        whenever(masterServiceRepository.findRebookIntervalDaysById(eq(serviceId))).thenReturn(56)
        whenever(crmAssembler.computePrediction(any(), eq(56)))
            .thenReturn(LocalDate.parse("2026-03-20"))
        whenever(crmAssembler.computeOverdue(any(), any())).thenReturn(2) // < overdueThresholdDays (7)

        val result = service.evaluate(c, emptySet())
        assertEquals(EligibilityResult.NOT_OVERDUE, result.result)
    }

    @Test
    fun `daily cap reached skipped`() {
        val c = candidate()
        val result = service.evaluate(c, setOf(clientId))
        assertEquals(EligibilityResult.DAILY_CAP_REACHED, result.result)
    }

    @Test
    fun `outside quiet hours skipped`() {
        // Clock at 22:00 Moscow = 19:00 UTC
        val lateNow = Instant.parse("2026-03-22T19:00:00Z")
        val lateClock = Clock.fixed(lateNow, ZoneOffset.UTC)
        val lateService = RebookEligibilityService(crmAssembler, bookingRepository, masterServiceRepository, properties, lateClock)

        val c = object : RebookCandidateProjection {
            override fun getClientId() = clientId
            override fun getClientName() = "Test"
            override fun getClientChatId() = 123L
            override fun getMasterId() = masterId
            override fun getMasterProfileId() = UUID.randomUUID()
            override fun getMasterDisplayName() = "Master"
            override fun getMasterSlug() = "master-slug"
            override fun getMasterTimezone() = "Europe/Moscow"
            override fun getLastServiceId() = UUID.randomUUID()
            override fun getLastServiceName() = "Haircut"
            override fun getLastServiceActive() = true
            override fun getLastVisitAt() = lateNow.minus(30, ChronoUnit.DAYS)
        }

        val dates = visitDates(60, 40, 20)
        whenever(bookingRepository.findCompletedVisitDatesByClientIdsAndMaster(any(), eq(masterId)))
            .thenReturn(dates)
        whenever(crmAssembler.computeInterval(any())).thenReturn(20)
        whenever(crmAssembler.computePrediction(any(), any()))
            .thenReturn(LocalDate.parse("2026-03-02"))
        whenever(crmAssembler.computeOverdue(any(), any())).thenReturn(20)

        val result = lateService.evaluate(c, emptySet())
        assertEquals(EligibilityResult.OUTSIDE_QUIET_HOURS, result.result)
    }

    @Test
    fun `not overdue returns null overdue days`() {
        val c = candidate()
        val dates = visitDates(30, 15)
        whenever(bookingRepository.findCompletedVisitDatesByClientIdsAndMaster(any(), eq(masterId)))
            .thenReturn(dates)
        whenever(crmAssembler.computeInterval(any())).thenReturn(15)
        whenever(crmAssembler.computePrediction(any(), any()))
            .thenReturn(LocalDate.parse("2026-03-25"))
        whenever(crmAssembler.computeOverdue(any(), any())).thenReturn(null) // not yet overdue

        val result = service.evaluate(c, emptySet())
        assertEquals(EligibilityResult.NOT_OVERDUE, result.result)
    }
}
