package com.qleex.inventory

import com.qleex.bot.dto.BookingNotificationData
import com.qleex.common.outbox.DomainEventType
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.kotlin.eq
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import tools.jackson.databind.ObjectMapper
import java.time.Instant
import java.util.UUID

@ExtendWith(MockitoExtension::class)
class InventoryDeductionHandlerTest {

    @Mock lateinit var deductionService: InventoryDeductionService

    private val objectMapper = ObjectMapper()

    private fun handler() = InventoryDeductionHandler(deductionService, objectMapper)

    private fun payload(bookingId: UUID?): String = objectMapper.writeValueAsString(
        BookingNotificationData(
            masterChatId = null,
            clientChatId = null,
            masterId = UUID.randomUUID(),
            clientId = UUID.randomUUID(),
            masterDisplayName = "Мастер",
            serviceName = "Маникюр",
            startsAt = Instant.parse("2026-06-01T10:00:00Z"),
            bookingId = bookingId,
        ),
    )

    @Test
    fun `deducts for the bookingId carried in the payload, NOT the outbox event id`() {
        val bookingId = UUID.randomUUID()
        val outboxEventId = UUID.randomUUID() // distinct generated id — must NOT be used for deduction

        handler().handle(DomainEventType.BOOKING_COMPLETED, payload(bookingId), outboxEventId)

        verify(deductionService).deductForBooking(eq(bookingId))
    }

    @Test
    fun `also deducts for AUTO_COMPLETED`() {
        val bookingId = UUID.randomUUID()

        handler().handle(DomainEventType.AUTO_COMPLETED, payload(bookingId), UUID.randomUUID())

        verify(deductionService).deductForBooking(eq(bookingId))
    }

    @Test
    fun `skips legacy events whose payload has no bookingId`() {
        handler().handle(DomainEventType.BOOKING_COMPLETED, payload(null), UUID.randomUUID())

        verify(deductionService, never()).deductForBooking(org.mockito.kotlin.any())
    }

    @Test
    fun `swallows malformed payload without throwing (best-effort, never breaks siblings)`() {
        handler().handle(DomainEventType.BOOKING_COMPLETED, "{ not json", UUID.randomUUID())

        verify(deductionService, never()).deductForBooking(org.mockito.kotlin.any())
    }
}
