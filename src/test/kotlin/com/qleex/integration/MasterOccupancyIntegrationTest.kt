package com.qleex.integration

import com.qleex.analytics.AnalyticsPeriod
import com.qleex.analytics.dto.WorkloadState
import com.qleex.analytics.query.MasterSelfAnalyticsQueries
import com.qleex.bookings.entity.Booking
import com.qleex.bookings.enums.BookingStatus
import com.qleex.bookings.repository.BookingRepository
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneOffset
import java.time.temporal.TemporalAdjusters

/**
 * #11 финмодуль — Фаза 7 occupancy for an individual master: available = schedule (MONDAY 09–18 = 540 min)
 * × matching weekdays in the period; booked = non-cancelled booking durations; percent = booked/available.
 */
class MasterOccupancyIntegrationTest : AbstractIntegrationTest() {

    @Autowired lateinit var queries: MasterSelfAnalyticsQueries

    @Autowired lateinit var bookingRepository: BookingRepository

    @Test
    fun `occupancy = booked over available for the master schedule`() {
        val setup = setupMasterWithSchedule() // MONDAY 09:00–18:00 → 540 available minutes per Monday
        val master = masterProfileRepository.findById(setup.masterId).orElseThrow()
        val service = masterServiceRepository.findById(setup.serviceId).orElseThrow()

        // A past Monday → single-day period with exactly one Monday (540 available minutes).
        val monday = LocalDate.now(ZoneOffset.UTC)
            .with(TemporalAdjusters.previousOrSame(java.time.DayOfWeek.MONDAY))
            .minusWeeks(1)
        val period = AnalyticsPeriod(monday, monday)

        // One 60-minute non-cancelled booking on that Monday.
        bookingRepository.saveAndFlush(
            Booking(
                client = setup.clientUser,
                master = master,
                service = service,
                startsAt = monday.atTime(LocalTime.of(10, 0)).toInstant(ZoneOffset.UTC),
                endsAt = monday.atTime(LocalTime.of(11, 0)).toInstant(ZoneOffset.UTC),
                status = BookingStatus.CONFIRMED,
                servicePriceSnapshotKopecks = 150_000,
                bookingNumber = bookingRepository.nextBookingNumber(),
            ),
        )

        val occ = queries.getOccupancy(setup.masterId, period)

        assertEquals(540, occ.availableMinutes)
        assertEquals(60, occ.bookedMinutes)
        assertEquals(11.11, occ.occupancyPercent!!, 0.1) // 60 / 540 * 100
        assertEquals(WorkloadState.UNDERUTILIZED, occ.workloadState)
    }
}
