package com.qleex.referral

import com.qleex.bot.dto.BookingNotificationData
import com.qleex.common.outbox.DomainEventType
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.kotlin.*
import tools.jackson.databind.ObjectMapper
import java.time.Instant
import java.util.UUID

@ExtendWith(MockitoExtension::class)
class ReferralRewardHandlerTest {

    @Mock lateinit var referralService: ReferralService

    private lateinit var handler: ReferralRewardHandler
    private val objectMapper: ObjectMapper = tools.jackson.databind.json.JsonMapper.builder().build()

    private val bookingId = UUID.fromString("00000000-0000-0000-0000-000000000040")
    private val outboxEventId = UUID.fromString("00000000-0000-0000-0000-0000000000ff")

    private fun payload(bookingId: UUID?) = objectMapper.writeValueAsString(
        BookingNotificationData(
            masterChatId = null,
            clientChatId = null,
            masterId = UUID.fromString("00000000-0000-0000-0000-000000000010"),
            clientId = UUID.fromString("00000000-0000-0000-0000-000000000001"),
            masterDisplayName = "Master",
            serviceName = "Haircut",
            startsAt = Instant.parse("2025-06-01T09:00:00Z"),
            bookingId = bookingId,
        ),
    )

    @BeforeEach
    fun setUp() {
        handler = ReferralRewardHandler(referralService, objectMapper)
    }

    @Test
    fun `subscribes to booking completion only`() {
        val types = handler.supportedTypes()

        assertTrue(DomainEventType.BOOKING_COMPLETED in types)
        assertTrue(DomainEventType.AUTO_COMPLETED in types)
        assertFalse(DomainEventType.BOOKING_CANCELLED in types)
        assertFalse(DomainEventType.AUTO_NO_SHOW in types)
    }

    @Test
    fun `delegates the booking id from the payload, not the outbox event id`() {
        handler.handle(DomainEventType.BOOKING_COMPLETED, payload(bookingId), outboxEventId)

        verify(referralService).onBookingCompleted(bookingId)
        verify(referralService, never()).onBookingCompleted(outboxEventId)
    }

    @Test
    fun `skips legacy events without a bookingId`() {
        handler.handle(DomainEventType.BOOKING_COMPLETED, payload(null), outboxEventId)

        verify(referralService, never()).onBookingCompleted(any())
    }

    @Test
    fun `never breaks sibling handlers when the reward fails`() {
        whenever(referralService.onBookingCompleted(bookingId)).thenThrow(IllegalStateException("boom"))

        assertDoesNotThrow {
            handler.handle(DomainEventType.BOOKING_COMPLETED, payload(bookingId), outboxEventId)
        }
    }
}
