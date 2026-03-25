package com.qleex.integration

import com.qleex.bookings.BookingService
import com.qleex.bookings.dto.CreateBookingDto
import com.qleex.common.outbox.OutboxProcessingService
import com.qleex.common.outbox.OutboxRepository
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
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

        val events = outboxRepository.findTop100ByProcessedAtIsNullOrderByCreatedAtAsc()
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
}
