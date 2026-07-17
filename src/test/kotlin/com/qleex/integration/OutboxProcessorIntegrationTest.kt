package com.qleex.integration

import com.qleex.bookings.BookingService
import com.qleex.bookings.dto.CreateBookingDto
import com.qleex.common.outbox.OutboxProcessingService
import com.qleex.common.outbox.OutboxRepository
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.time.Instant
import org.mockito.kotlin.any
import org.mockito.kotlin.verify
import org.springframework.beans.factory.annotation.Autowired
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.TemporalAdjusters

class OutboxProcessorIntegrationTest : AbstractIntegrationTest() {

    @Autowired
    lateinit var bookingService: BookingService

    @Autowired
    lateinit var outboxProcessingService: OutboxProcessingService

    @Autowired
    lateinit var outboxRepository: OutboxRepository

    private fun futureMonday10am(): java.time.Instant {
        val monday = LocalDate.now()
            .plusWeeks(2)
            .with(TemporalAdjusters.nextOrSame(DayOfWeek.MONDAY))
        return monday.atTime(10, 0).atZone(ZoneId.of("Europe/Moscow")).toInstant()
    }

    @Test
    fun `creating booking inserts unprocessed outbox event`() {
        val setup = setupMasterWithSchedule()

        bookingService.createBooking(
            setup.clientUser,
            CreateBookingDto(
                masterId = setup.masterId,
                serviceId = setup.serviceId,
                startsAt = futureMonday10am(),
            ),
        )

        val events = outboxRepository.findUnprocessedForUpdate()
        assertEquals(1, events.size)
        assertEquals("BOOKING_CREATED", events[0].eventType)
        assertNull(events[0].processedAt)
    }

    @Test
    fun `processEvents marks outbox event as processed`() {
        val setup = setupMasterWithSchedule()

        bookingService.createBooking(
            setup.clientUser,
            CreateBookingDto(
                masterId = setup.masterId,
                serviceId = setup.serviceId,
                startsAt = futureMonday10am(),
            ),
        )

        // Process outbox events
        outboxProcessingService.processEvents()

        // All events should now be processed
        val allEvents = outboxRepository.findAll()
        assertEquals(1, allEvents.size)
        assertNotNull(allEvents[0].processedAt)

        // NotificationService was called
        verify(notificationService).notifyMasterNewBooking(any())
    }

    @Test
    fun `processEvents is idempotent`() {
        val setup = setupMasterWithSchedule()

        bookingService.createBooking(
            setup.clientUser,
            CreateBookingDto(
                masterId = setup.masterId,
                serviceId = setup.serviceId,
                startsAt = futureMonday10am(),
            ),
        )

        // First processing
        outboxProcessingService.processEvents()

        val eventsAfterFirst = outboxRepository.findAll()
        assertEquals(1, eventsAfterFirst.size)
        val processedAt = eventsAfterFirst[0].processedAt
        assertNotNull(processedAt)

        // Second processing — should be a no-op
        outboxProcessingService.processEvents()

        val eventsAfterSecond = outboxRepository.findAll()
        assertEquals(1, eventsAfterSecond.size)
        assertEquals(processedAt, eventsAfterSecond[0].processedAt)
    }

    // H1 — the two-phase claim's visibility window: a freshly-claimed (but not yet
    // processed) event is NOT re-selected, so a second processor / next tick can't
    // double-dispatch it; a STALE claim (older than the window, e.g. a crashed pod)
    // becomes claimable again, preserving at-least-once delivery.
    @Test
    fun `findClaimableForUpdate skips a fresh claim but reclaims a stale one`() {
        val setup = setupMasterWithSchedule()
        bookingService.createBooking(
            setup.clientUser,
            CreateBookingDto(
                masterId = setup.masterId,
                serviceId = setup.serviceId,
                startsAt = futureMonday10am(),
            ),
        )
        val event = outboxRepository.findAll().first { it.processedAt == null }
        val now = Instant.now()
        val staleBefore = now.minusSeconds(300) // 5-min visibility window

        // Fresh claim (claimed just now) → excluded.
        event.claimedAt = now
        outboxRepository.saveAndFlush(event)
        assertFalse(
            outboxRepository.findClaimableForUpdate(staleBefore, 100).any { it.id == event.id },
            "a claim inside the visibility window must not be re-selectable",
        )

        // Stale claim (older than the window) → reclaimed.
        event.claimedAt = now.minusSeconds(600)
        outboxRepository.saveAndFlush(event)
        assertTrue(
            outboxRepository.findClaimableForUpdate(staleBefore, 100).any { it.id == event.id },
            "a claim older than the visibility window must be reclaimable",
        )

        // Never-claimed events are always claimable (claimed_at IS NULL).
        event.claimedAt = null
        outboxRepository.saveAndFlush(event)
        assertTrue(
            outboxRepository.findClaimableForUpdate(staleBefore, 100).any { it.id == event.id },
        )
    }

    // H1 (HIGH #2 from review) — a HANDLED handler failure must persist retryCount=1 through
    // the real per-event commit, retry EXACTLY once this tick (no same-tick reprocess loop),
    // and keep claimed_at stamped so the visibility window paces the retry. Force
    // BookingNotificationHandler to throw by making the mocked NotificationService blow up.
    @Test
    fun `processEvents on a handled failure bumps retryCount once and defers retry to the window`() {
        val setup = setupMasterWithSchedule()
        org.mockito.kotlin.whenever(notificationService.notifyMasterNewBooking(org.mockito.kotlin.any()))
            .thenThrow(RuntimeException("boom"))
        bookingService.createBooking(
            setup.clientUser,
            CreateBookingDto(
                masterId = setup.masterId,
                serviceId = setup.serviceId,
                startsAt = futureMonday10am(),
            ),
        )
        val eventId = outboxRepository.findAll().first { it.processedAt == null }.id!!

        outboxProcessingService.processEvents()

        val row = outboxRepository.findById(eventId).orElseThrow()
        assertNull(row.processedAt, "a failed event must not be marked processed")
        assertNotNull(row.claimedAt, "a handled failure keeps the claim stamped (window = retry backoff)")
        // Exactly one attempt — proves the cleared-claim same-tick retry storm is gone.
        assertEquals(1, row.retryCount)
        // Fresh claim ⇒ NOT reclaimable under the real window (staleBefore = now − window),
        // but reclaimable once the window has elapsed (simulated by advancing staleBefore).
        assertFalse(
            outboxRepository.findClaimableForUpdate(Instant.now().minusSeconds(300), 100).any { it.id == eventId },
        )
        assertTrue(
            outboxRepository.findClaimableForUpdate(Instant.now().plusSeconds(3600), 100).any { it.id == eventId },
        )
    }

    // H1 — end-to-end: processEvents stamps claimed_at during the claim phase and
    // clears the row from the claimable set by setting processed_at.
    @Test
    fun `processEvents leaves a processed event out of the claimable set`() {
        val setup = setupMasterWithSchedule()
        bookingService.createBooking(
            setup.clientUser,
            CreateBookingDto(
                masterId = setup.masterId,
                serviceId = setup.serviceId,
                startsAt = futureMonday10am(),
            ),
        )

        outboxProcessingService.processEvents()

        val processed = outboxRepository.findAll().single()
        assertNotNull(processed.processedAt)
        // Processed rows are never claimable again regardless of claimed_at.
        assertFalse(
            outboxRepository.findClaimableForUpdate(Instant.now(), 100).any { it.id == processed.id },
        )
    }
}
