package com.qleex.chat

import com.qleex.bot.dto.BookingNotificationData
import com.qleex.chat.enums.ChatMessageVisibility
import com.qleex.common.outbox.DomainEventType
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.eq
import org.mockito.kotlin.isNull
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import tools.jackson.databind.ObjectMapper
import java.time.Instant
import java.util.UUID

@ExtendWith(MockitoExtension::class)
class BookingChatSystemMessageHandlerTest {

    @Mock lateinit var chatService: ChatService
    @Mock lateinit var objectMapper: ObjectMapper

    private val bookingId = UUID.fromString("00000000-0000-0000-0000-000000000040")

    private fun data() = BookingNotificationData(
        masterChatId = null, clientChatId = null,
        masterId = UUID.randomUUID(), clientId = UUID.randomUUID(),
        masterDisplayName = "Master", serviceName = "Маникюр",
        startsAt = Instant.parse("2025-06-01T10:00:00Z"), masterTimezone = "Europe/Moscow",
        bookingId = bookingId,
    )

    private fun handler() = BookingChatSystemMessageHandler(chatService, objectMapper)

    @Test
    fun `BOOKING_CREATED posts a MASTER_ONLY card with a deterministic id`() {
        whenever(objectMapper.readValue(any<String>(), eq(BookingNotificationData::class.java))).thenReturn(data())
        whenever(chatService.postSystemMessageByBookingId(any(), any(), any(), any(), anyOrNull())).thenReturn(true)

        handler().handle(DomainEventType.BOOKING_CREATED, "{}", UUID.randomUUID())

        val expectedId = UUID.nameUUIDFromBytes("chat-sys:BOOKING_CREATED:$bookingId".toByteArray())
        // Lifecycle cards carry no inline action → systemAction is null.
        verify(chatService).postSystemMessageByBookingId(eq(bookingId), any(), eq(ChatMessageVisibility.MASTER_ONLY), eq(expectedId), isNull())
    }

    @Test
    fun `BOOKING_CONFIRMED posts an ALL-visible card`() {
        whenever(objectMapper.readValue(any<String>(), eq(BookingNotificationData::class.java))).thenReturn(data())
        whenever(chatService.postSystemMessageByBookingId(any(), any(), any(), any(), anyOrNull())).thenReturn(true)

        handler().handle(DomainEventType.BOOKING_CONFIRMED, "{}", UUID.randomUUID())

        verify(chatService).postSystemMessageByBookingId(eq(bookingId), any(), eq(ChatMessageVisibility.ALL), any(), isNull())
    }

    @Test
    fun `supports the booking lifecycle events`() {
        val s = handler().supportedTypes()
        assertEquals(true, s.contains(DomainEventType.BOOKING_CREATED))
        assertEquals(true, s.contains(DomainEventType.REMINDER_24H))
    }
}
