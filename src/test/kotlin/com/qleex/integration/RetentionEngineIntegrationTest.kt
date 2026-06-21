package com.qleex.integration

import com.qleex.analytics.AnalyticsPeriod
import com.qleex.analytics.query.RetentionRevenueQueries
import com.qleex.bookings.entity.Booking
import com.qleex.bookings.enums.BookingStatus
import com.qleex.bookings.repository.BookingRepository
import com.qleex.masters.repository.MasterServiceRepository
import com.qleex.retention.RebookAttributionService
import com.qleex.retention.entity.RetentionReminder
import com.qleex.retention.enums.ReminderStatus
import com.qleex.retention.enums.ReminderTriggerType
import com.qleex.retention.repository.RebookManualCandidateRepository
import com.qleex.retention.repository.RetentionReminderRepository
import com.qleex.users.entity.User
import com.qleex.users.enums.Role
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import java.time.Instant
import java.time.temporal.ChronoUnit

/**
 * Real-Postgres validation of the «Возврат клиентов» native queries + attribution writer (Батч 3,
 * Инкр.1-3): the manual candidate detection, the recovered-revenue JOIN, and the reminder→booking
 * attribution. The unit tests mock the repos, so the raw SQL / projection mapping is only exercised here.
 */
class RetentionEngineIntegrationTest : AbstractIntegrationTest() {

    @Autowired lateinit var bookingRepository: BookingRepository
    @Autowired lateinit var serviceRepository: MasterServiceRepository
    @Autowired lateinit var reminderRepository: RetentionReminderRepository
    @Autowired lateinit var candidateRepository: RebookManualCandidateRepository
    @Autowired lateinit var revenueQueries: RetentionRevenueQueries
    @Autowired lateinit var attributionService: RebookAttributionService

    // Real now: the attribution writer + queries run on the live clock, so fixtures are relative to it
    // (date-independent — a fixed 2026-06-01 would drift out of the 30-day attribution window over time).
    private val now: Instant = Instant.now()
    private val overdueCutoff = now.minus(30, ChronoUnit.DAYS)
    private val cooldownCutoff = now.minus(14, ChronoUnit.DAYS)

    private fun completedBooking(client: User, masterId: java.util.UUID, serviceId: java.util.UUID, startsAt: Instant, completedAt: Instant?, priceKopecks: Long, number: Long): Booking {
        val master = masterProfileRepository.findById(masterId).orElseThrow()
        val service = serviceRepository.findById(serviceId).orElseThrow()
        return bookingRepository.save(
            Booking(
                client = client, master = master, service = service,
                startsAt = startsAt, endsAt = startsAt.plus(1, ChronoUnit.HOURS),
                status = BookingStatus.COMPLETED, completedAt = completedAt,
                servicePriceSnapshotKopecks = priceKopecks, bookingNumber = number,
            ),
        )
    }

    @Test
    fun `manual candidate detection surfaces a lapsed client with no recent reminder`() {
        val setup = setupMasterWithSchedule()
        // Client A: an old COMPLETED visit (60d ago), no future booking, no reminder → a candidate.
        completedBooking(setup.clientUser, setup.masterId, setup.serviceId, now.minus(60, ChronoUnit.DAYS), now.minus(60, ChronoUnit.DAYS), 250_000, 1)

        val candidates = candidateRepository.findCandidatesForMaster(setup.masterId, overdueCutoff, cooldownCutoff, 200)
        val count = candidateRepository.countCandidatesForMaster(setup.masterId, overdueCutoff, cooldownCutoff)

        assertEquals(1, candidates.size)
        assertEquals(setup.clientUser.id, candidates.first().getClientId())
        assertEquals(setup.serviceId, candidates.first().getLastServiceId())
        assertEquals(1L, count)
    }

    @Test
    fun `a recent reminder puts the client in cooldown — excluded from candidates`() {
        val setup = setupMasterWithSchedule()
        completedBooking(setup.clientUser, setup.masterId, setup.serviceId, now.minus(60, ChronoUnit.DAYS), now.minus(60, ChronoUnit.DAYS), 250_000, 1)
        val master = masterProfileRepository.findById(setup.masterId).orElseThrow()
        reminderRepository.save(
            RetentionReminder(
                client = setup.clientUser, master = master, triggerType = ReminderTriggerType.SMART_REBOOK,
                status = ReminderStatus.DISPATCHED, overdueDays = 30,
                createdAt = now.minus(3, ChronoUnit.DAYS), dispatchedAt = now.minus(3, ChronoUnit.DAYS),
            ),
        )

        assertEquals(0L, candidateRepository.countCandidatesForMaster(setup.masterId, overdueCutoff, cooldownCutoff))
    }

    @Test
    fun `attribution credits a dispatched reminder, and recovered-revenue sums the converted booking`() {
        val setup = setupMasterWithSchedule()
        val master = masterProfileRepository.findById(setup.masterId).orElseThrow()
        // A DISPATCHED reminder within the attribution window, not yet converted.
        reminderRepository.saveAndFlush(
            RetentionReminder(
                client = setup.clientUser, master = master, triggerType = ReminderTriggerType.SMART_REBOOK,
                status = ReminderStatus.DISPATCHED, overdueDays = 30,
                createdAt = now.minus(5, ChronoUnit.DAYS), dispatchedAt = now.minus(5, ChronoUnit.DAYS),
            ),
        )
        // The client returns and books — a COMPLETED visit (completed within the report period).
        val recovered = completedBooking(setup.clientUser, setup.masterId, setup.serviceId, now.minus(1, ChronoUnit.DAYS), now.minus(1, ChronoUnit.DAYS), 300_000, 2)

        attributionService.markConverted(setup.clientUser.id!!, setup.masterId, recovered.id!!)

        val reminder = reminderRepository.findAll().first { it.client.id == setup.clientUser.id }
        assertEquals(recovered.id, reminder.convertedBookingId, "reminder credited to the recovered booking")
        assertNotNull(reminder.convertedAt)

        val period = AnalyticsPeriod(now.minus(30, ChronoUnit.DAYS).atZone(java.time.ZoneOffset.UTC).toLocalDate(), now.atZone(java.time.ZoneOffset.UTC).toLocalDate())
        assertEquals(300_000L, revenueQueries.recoveredKopecksForMaster(setup.masterId, period))
        assertEquals(1L, revenueQueries.recoveredCountForMaster(setup.masterId, period))
        assertTrue(revenueQueries.sentCountForMaster(setup.masterId, period) >= 1L)
    }
}
