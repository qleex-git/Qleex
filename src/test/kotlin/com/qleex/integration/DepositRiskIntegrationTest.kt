package com.qleex.integration

import com.qleex.bookings.BookingService
import com.qleex.bookings.dto.CreateBookingDto
import com.qleex.bookings.entity.Booking
import com.qleex.bookings.enums.BookingStatus
import com.qleex.bookings.repository.BookingRepository
import com.qleex.deposit.DepositRiskLevel
import com.qleex.masters.repository.MasterServiceRepository
import com.qleex.users.entity.User
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.test.context.TestPropertySource
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import java.time.temporal.TemporalAdjusters
import java.util.UUID

/**
 * Real-Postgres validation of the deposit-by-risk engine (#1, Инкр.1): V50 columns map + round-trip,
 * the deterministic decision is computed from real reputation queries, and it's persisted on the new
 * booking + drives `depositPercentSnapshot` — all with payments OFF (rail-independent). The flag is on
 * via @TestPropertySource; the unit test (DepositRiskServiceTest) covers the rule matrix.
 */
@TestPropertySource(properties = ["app.deposit.risk.enabled=true"])
class DepositRiskIntegrationTest : AbstractIntegrationTest() {

    @Autowired lateinit var bookingService: BookingService
    @Autowired lateinit var bookingRepository: BookingRepository
    @Autowired lateinit var serviceRepository: MasterServiceRepository

    private val now: Instant = Instant.now()
    private val monday: LocalDate = LocalDate.now().plusWeeks(2)
        .with(TemporalAdjusters.nextOrSame(java.time.DayOfWeek.MONDAY))

    private fun noShowBooking(client: User, masterId: UUID, serviceId: UUID, noShowAt: Instant, number: Long): Booking {
        val master = masterProfileRepository.findById(masterId).orElseThrow()
        val service = serviceRepository.findById(serviceId).orElseThrow()
        return bookingRepository.save(
            Booking(
                client = client, master = master, service = service,
                startsAt = noShowAt, endsAt = noShowAt.plus(1, ChronoUnit.HOURS),
                status = BookingStatus.NO_SHOW, noShowAt = noShowAt,
                servicePriceSnapshotKopecks = 250_000, bookingNumber = number,
            ),
        )
    }

    private fun bookMonday(setup: MasterSetup): Booking {
        val startsAt = monday.atTime(LocalTime.of(10, 0)).atZone(ZoneId.of("Europe/Moscow")).toInstant()
        val dto = CreateBookingDto(masterId = setup.masterId, serviceId = setup.serviceId, startsAt = startsAt)
        val result = bookingService.createBooking(setup.clientUser, dto)
        return bookingRepository.findById(result.id).orElseThrow()
    }

    @Test
    fun `repeated no-shows persist a HIGH-risk deposit decision and drive the snapshot (payments off)`() {
        val setup = setupMasterWithSchedule()
        // 2 NO_SHOWs in window → HIGH (>= highRiskNoShowThreshold); still below the createBooking hard-block (3).
        // High booking_number values avoid colliding with the seq-driven number createBooking generates.
        noShowBooking(setup.clientUser, setup.masterId, setup.serviceId, now.minus(20, ChronoUnit.DAYS), 90_001)
        noShowBooking(setup.clientUser, setup.masterId, setup.serviceId, now.minus(10, ChronoUnit.DAYS), 90_002)

        val saved = bookMonday(setup)

        assertEquals(DepositRiskLevel.HIGH, saved.riskLevel)
        assertEquals(50, saved.recommendedDepositPercent)
        assertEquals(true, saved.depositRequired)
        assertEquals(50, saved.depositPercentSnapshot) // risk-% drives the charged % (charge itself still gated)
    }

    @Test
    fun `cold-start client gets a MEDIUM signal with no forced deposit (new-to-master 0%)`() {
        val setup = setupMasterWithSchedule()

        val saved = bookMonday(setup) // no history at all

        assertEquals(DepositRiskLevel.MEDIUM, saved.riskLevel)
        assertEquals(0, saved.recommendedDepositPercent)
        assertEquals(false, saved.depositRequired)
        assertEquals(0, saved.depositPercentSnapshot)
    }
}
