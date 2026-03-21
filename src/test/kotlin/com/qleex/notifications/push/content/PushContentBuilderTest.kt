package com.qleex.notifications.push.content

import com.qleex.bot.dto.BookingNotificationData
import com.qleex.bookings.enums.CancelledBy
import com.qleex.common.outbox.DomainEventType
import com.qleex.notifications.content.DeepLinkBuilder
import com.qleex.notifications.content.NotificationContentBuilder.RecipientRole
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.kotlin.*
import java.time.Instant
import java.util.UUID

@ExtendWith(MockitoExtension::class)
class PushContentBuilderTest {

    @Mock
    lateinit var deepLinkBuilder: DeepLinkBuilder

    private lateinit var builder: PushContentBuilder

    private val bookingId = UUID.randomUUID()
    private val masterId = UUID.randomUUID()
    private val clientId = UUID.randomUUID()

    @BeforeEach
    fun setUp() {
        builder = PushContentBuilder(deepLinkBuilder)
        whenever(deepLinkBuilder.bookingNotificationLink(any(), any()))
            .thenReturn("/bookings?open=$bookingId")
    }

    private fun bookingData(cancelledBy: CancelledBy? = null) = BookingNotificationData(
        masterChatId = 123L,
        clientChatId = 456L,
        masterId = masterId,
        clientId = clientId,
        masterDisplayName = "Мария",
        serviceName = "Стрижка",
        startsAt = Instant.parse("2026-03-20T10:00:00Z"),
        cancelledBy = cancelledBy,
        masterTimezone = "Europe/Moscow",
        priceKopecks = 200000,
        bookingId = bookingId,
    )

    @Test
    fun `all 9 event types return non-null for booking push`() {
        val types = listOf(
            DomainEventType.BOOKING_CREATED,
            DomainEventType.BOOKING_CONFIRMED,
            DomainEventType.BOOKING_CANCELLED,
            DomainEventType.BOOKING_COMPLETED,
            DomainEventType.AUTO_COMPLETED,
            DomainEventType.REMINDER_24H,
            DomainEventType.REMINDER_1H,
            DomainEventType.REVIEW_CREATED,
        )

        for (type in types) {
            val data = if (type == DomainEventType.BOOKING_CANCELLED) bookingData(CancelledBy.CLIENT) else bookingData()
            val result = builder.buildBookingPush(type, data, RecipientRole.CLIENT, bookingId)
            assertNotNull(result, "Expected non-null push for $type")
        }
    }

    @Test
    fun `collapseKey contains bookingId`() {
        val result = builder.buildBookingPush(
            DomainEventType.BOOKING_CREATED, bookingData(), RecipientRole.MASTER, bookingId,
        )!!

        assertEquals("booking-$bookingId", result.collapseKey)
    }

    @Test
    fun `navigation contains BOOKING entity type and webUrl`() {
        val result = builder.buildBookingPush(
            DomainEventType.BOOKING_CONFIRMED, bookingData(), RecipientRole.CLIENT, bookingId,
        )!!

        assertEquals("BOOKING", result.navigation.entityType)
        assertEquals(bookingId.toString(), result.navigation.entityId)
        assertTrue(result.navigation.webUrl.contains(bookingId.toString()))
    }

    @Test
    fun `unsupported event type returns null`() {
        val result = builder.buildBookingPush(
            DomainEventType.BOOKING_RESCHEDULED, bookingData(), RecipientRole.CLIENT, bookingId,
        )
        assertNull(result)
    }

    @Test
    fun `BOOKING_CANCELLED includes cancellation info`() {
        val result = builder.buildBookingPush(
            DomainEventType.BOOKING_CANCELLED, bookingData(CancelledBy.MASTER), RecipientRole.CLIENT, bookingId,
        )!!

        assertTrue(result.body.contains("мастером"))
    }

    @Test
    fun `REMINDER_1H has HIGH priority`() {
        val result = builder.buildBookingPush(
            DomainEventType.REMINDER_1H, bookingData(), RecipientRole.CLIENT, bookingId,
        )!!

        assertEquals(com.qleex.notifications.push.payload.PushPriority.HIGH, result.priority)
    }
}
