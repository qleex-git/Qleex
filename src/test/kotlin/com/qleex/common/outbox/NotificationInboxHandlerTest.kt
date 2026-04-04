package com.qleex.common.outbox

import com.qleex.bookings.enums.CancelledBy
import com.qleex.bot.dto.BookingNotificationData
import com.qleex.notifications.InboxNotificationService
import com.qleex.notifications.enums.NotificationEntityType
import com.qleex.notifications.enums.NotificationType
import com.qleex.payments.dto.TipEventData
import com.qleex.payments.enums.PaymentMode
import com.qleex.reviews.dto.ReviewReplyEventData
import com.qleex.support.enums.TicketCategory
import com.qleex.support.enums.TicketSeverity
import com.qleex.support.enums.TicketType
import com.qleex.users.enums.Role
import org.junit.jupiter.api.Assertions.assertEquals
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
class NotificationInboxHandlerTest {

    @Mock lateinit var inboxService: InboxNotificationService

    @Mock lateinit var objectMapper: ObjectMapper

    private lateinit var handler: NotificationInboxHandler

    private val masterId = UUID.randomUUID()
    private val clientId = UUID.randomUUID()
    private val aggregateId = UUID.randomUUID()

    private val bookingData = BookingNotificationData(
        masterChatId = 123L,
        clientChatId = 456L,
        masterId = masterId,
        clientId = clientId,
        masterDisplayName = "Master",
        serviceName = "Haircut",
        startsAt = Instant.parse("2025-06-01T10:00:00Z"),
        masterTimezone = "Europe/Moscow",
    )

    private val ticketData = TicketEventData(
        ticketId = aggregateId,
        authorId = clientId,
        authorRole = Role.CLIENT,
        type = TicketType.GENERAL,
        category = TicketCategory.OTHER,
        severity = TicketSeverity.STANDARD,
        subject = "Test subject",
    )

    @BeforeEach
    fun setUp() {
        handler = NotificationInboxHandler(inboxService, objectMapper)
    }

    private val reviewReplyData = ReviewReplyEventData(
        reviewId = aggregateId,
        clientId = clientId,
        clientChatId = 456L,
        masterDisplayName = "Master",
        serviceName = "Haircut",
    )

    @Test
    fun `supportedTypes returns all 16 types`() {
        assertEquals(16, handler.supportedTypes().size)
    }

    @Test
    fun `BOOKING_CREATED notifies master with entityId`() {
        whenever(objectMapper.readValue(eq("{}"), eq(BookingNotificationData::class.java))).thenReturn(bookingData)

        handler.handle(DomainEventType.BOOKING_CREATED, "{}", aggregateId)

        verify(inboxService).create(
            recipientId = eq(masterId),
            type = eq(NotificationType.BOOKING_CREATED),
            title = eq("Новая запись"),
            body = any(),
            entityId = eq(aggregateId),
            entityType = eq(NotificationEntityType.BOOKING),
        )
    }

    @Test
    fun `BOOKING_CONFIRMED notifies client`() {
        whenever(objectMapper.readValue(eq("{}"), eq(BookingNotificationData::class.java))).thenReturn(bookingData)

        handler.handle(DomainEventType.BOOKING_CONFIRMED, "{}", aggregateId)

        verify(inboxService).create(
            recipientId = eq(clientId),
            type = eq(NotificationType.BOOKING_CONFIRMED),
            title = eq("Запись подтверждена"),
            body = any(),
            entityId = eq(aggregateId),
            entityType = eq(NotificationEntityType.BOOKING),
        )
    }

    @Test
    fun `BOOKING_CANCELLED by client notifies master`() {
        val cancelledData = bookingData.copy(cancelledBy = CancelledBy.CLIENT)
        whenever(objectMapper.readValue(eq("{}"), eq(BookingNotificationData::class.java))).thenReturn(cancelledData)

        handler.handle(DomainEventType.BOOKING_CANCELLED, "{}", aggregateId)

        verify(inboxService).create(
            recipientId = eq(masterId),
            type = eq(NotificationType.BOOKING_CANCELLED),
            title = eq("Запись отменена"),
            body = any(),
            entityId = eq(aggregateId),
            entityType = eq(NotificationEntityType.BOOKING),
        )
    }

    @Test
    fun `BOOKING_CANCELLED by master notifies client`() {
        val cancelledData = bookingData.copy(cancelledBy = CancelledBy.MASTER)
        whenever(objectMapper.readValue(eq("{}"), eq(BookingNotificationData::class.java))).thenReturn(cancelledData)

        handler.handle(DomainEventType.BOOKING_CANCELLED, "{}", aggregateId)

        verify(inboxService).create(
            recipientId = eq(clientId),
            type = eq(NotificationType.BOOKING_CANCELLED),
            title = eq("Запись отменена"),
            body = any(),
            entityId = eq(aggregateId),
            entityType = eq(NotificationEntityType.BOOKING),
        )
    }

    @Test
    fun `BOOKING_COMPLETED notifies client`() {
        whenever(objectMapper.readValue(eq("{}"), eq(BookingNotificationData::class.java))).thenReturn(bookingData)

        handler.handle(DomainEventType.BOOKING_COMPLETED, "{}", aggregateId)

        verify(inboxService).create(
            recipientId = eq(clientId),
            type = eq(NotificationType.BOOKING_COMPLETED),
            title = eq("Визит завершён"),
            body = any(),
            entityId = eq(aggregateId),
            entityType = eq(NotificationEntityType.BOOKING),
        )
    }

    @Test
    fun `BOOKING_NO_SHOW notifies master`() {
        whenever(objectMapper.readValue(eq("{}"), eq(BookingNotificationData::class.java))).thenReturn(bookingData)

        handler.handle(DomainEventType.BOOKING_NO_SHOW, "{}", aggregateId)

        verify(inboxService).create(
            recipientId = eq(masterId),
            type = eq(NotificationType.BOOKING_NO_SHOW),
            title = eq("Клиент не пришёл"),
            body = any(),
            entityId = eq(aggregateId),
            entityType = eq(NotificationEntityType.BOOKING),
        )
    }

    @Test
    fun `AUTO_NO_SHOW notifies master`() {
        whenever(objectMapper.readValue(eq("{}"), eq(BookingNotificationData::class.java))).thenReturn(bookingData)

        handler.handle(DomainEventType.AUTO_NO_SHOW, "{}", aggregateId)

        verify(inboxService).create(
            recipientId = eq(masterId),
            type = eq(NotificationType.AUTO_NO_SHOW),
            title = eq("Автоматическая неявка"),
            body = any(),
            entityId = eq(aggregateId),
            entityType = eq(NotificationEntityType.BOOKING),
        )
    }

    @Test
    fun `REMINDER_24H notifies both client and master`() {
        whenever(objectMapper.readValue(eq("{}"), eq(BookingNotificationData::class.java))).thenReturn(bookingData)

        handler.handle(DomainEventType.REMINDER_24H, "{}", aggregateId)

        verify(inboxService).create(
            recipientId = eq(clientId),
            type = eq(NotificationType.REMINDER_24H),
            title = eq("Напоминание о записи"),
            body = any(),
            entityId = eq(aggregateId),
            entityType = eq(NotificationEntityType.BOOKING),
        )
        verify(inboxService).create(
            recipientId = eq(masterId),
            type = eq(NotificationType.REMINDER_24H),
            title = eq("Напоминание о записи"),
            body = any(),
            entityId = eq(aggregateId),
            entityType = eq(NotificationEntityType.BOOKING),
        )
    }

    @Test
    fun `REMINDER_1H notifies both client and master`() {
        whenever(objectMapper.readValue(eq("{}"), eq(BookingNotificationData::class.java))).thenReturn(bookingData)

        handler.handle(DomainEventType.REMINDER_1H, "{}", aggregateId)

        verify(inboxService).create(
            recipientId = eq(clientId),
            type = eq(NotificationType.REMINDER_1H),
            title = eq("Запись через 1 час"),
            body = any(),
            entityId = eq(aggregateId),
            entityType = eq(NotificationEntityType.BOOKING),
        )
        verify(inboxService).create(
            recipientId = eq(masterId),
            type = eq(NotificationType.REMINDER_1H),
            title = eq("Запись через 1 час"),
            body = any(),
            entityId = eq(aggregateId),
            entityType = eq(NotificationEntityType.BOOKING),
        )
    }

    @Test
    fun `REVIEW_CREATED notifies master`() {
        whenever(objectMapper.readValue(eq("{}"), eq(BookingNotificationData::class.java))).thenReturn(bookingData)

        handler.handle(DomainEventType.REVIEW_CREATED, "{}", aggregateId)

        verify(inboxService).create(
            recipientId = eq(masterId),
            type = eq(NotificationType.REVIEW_CREATED),
            title = eq("Новый отзыв"),
            body = any(),
            entityId = eq(aggregateId),
            entityType = eq(NotificationEntityType.BOOKING),
        )
    }

    @Test
    fun `REVIEW_REPLY creates inbox notification for client`() {
        whenever(objectMapper.readValue(eq("{}"), eq(ReviewReplyEventData::class.java))).thenReturn(reviewReplyData)

        handler.handle(DomainEventType.REVIEW_REPLY, "{}", aggregateId)

        verify(inboxService).create(
            recipientId = eq(clientId),
            type = eq(NotificationType.REVIEW_REPLY),
            title = eq("Мастер ответил на отзыв"),
            body = any(),
            entityId = eq(aggregateId),
            entityType = eq(NotificationEntityType.REVIEW),
        )
    }

    @Test
    fun `TICKET_REPLY_ADDED notifies ticket author`() {
        whenever(objectMapper.readValue(eq("{}"), eq(TicketEventData::class.java))).thenReturn(ticketData)

        handler.handle(DomainEventType.TICKET_REPLY_ADDED, "{}", aggregateId)

        verify(inboxService).create(
            recipientId = eq(clientId),
            type = eq(NotificationType.TICKET_REPLY_ADDED),
            title = eq("Ответ на обращение"),
            body = eq("Test subject"),
            entityId = eq(aggregateId),
            entityType = eq(NotificationEntityType.TICKET),
        )
    }

    @Test
    fun `TICKET_RESOLVED notifies ticket author`() {
        whenever(objectMapper.readValue(eq("{}"), eq(TicketEventData::class.java))).thenReturn(ticketData)

        handler.handle(DomainEventType.TICKET_RESOLVED, "{}", aggregateId)

        verify(inboxService).create(
            recipientId = eq(clientId),
            type = eq(NotificationType.TICKET_RESOLVED),
            title = eq("Обращение решено"),
            body = eq("Test subject"),
            entityId = eq(aggregateId),
            entityType = eq(NotificationEntityType.TICKET),
        )
    }

    @Test
    fun `AUTO_COMPLETED notifies client as completed`() {
        whenever(objectMapper.readValue(eq("{}"), eq(BookingNotificationData::class.java))).thenReturn(bookingData)

        handler.handle(DomainEventType.AUTO_COMPLETED, "{}", aggregateId)

        verify(inboxService).create(
            recipientId = eq(clientId),
            type = eq(NotificationType.AUTO_COMPLETED),
            title = eq("Визит завершён"),
            body = any(),
            entityId = eq(aggregateId),
            entityType = eq(NotificationEntityType.BOOKING),
        )
    }

    @Test
    fun `BOOKING_CREATED body includes price suffix when priceKopecks set`() {
        val dataWithPrice = bookingData.copy(priceKopecks = 200_000, paymentMode = PaymentMode.FULL_CARD)
        whenever(objectMapper.readValue(eq("{}"), eq(BookingNotificationData::class.java))).thenReturn(dataWithPrice)

        handler.handle(DomainEventType.BOOKING_CREATED, "{}", aggregateId)

        verify(inboxService).create(
            recipientId = eq(masterId),
            type = eq(NotificationType.BOOKING_CREATED),
            title = eq("Новая запись"),
            body = argThat { contains("000₽") },
            entityId = eq(aggregateId),
            entityType = eq(NotificationEntityType.BOOKING),
        )
    }

    @Test
    fun `BOOKING_CREATED body has no price suffix when priceKopecks is zero`() {
        whenever(objectMapper.readValue(eq("{}"), eq(BookingNotificationData::class.java))).thenReturn(bookingData)

        handler.handle(DomainEventType.BOOKING_CREATED, "{}", aggregateId)

        verify(inboxService).create(
            recipientId = eq(masterId),
            type = eq(NotificationType.BOOKING_CREATED),
            title = eq("Новая запись"),
            body = argThat { !contains("₽") },
            entityId = eq(aggregateId),
            entityType = eq(NotificationEntityType.BOOKING),
        )
    }

    @Test
    fun `TIP_RECEIVED creates inbox notification for master`() {
        val tipData = TipEventData(
            tipPaymentId = aggregateId,
            bookingId = UUID.randomUUID(),
            masterId = masterId,
            masterChatId = 123L,
            clientName = "Client",
            amountRubles = 300,
            serviceName = "Haircut",
        )
        whenever(objectMapper.readValue(eq("{}"), eq(TipEventData::class.java))).thenReturn(tipData)

        handler.handle(DomainEventType.TIP_RECEIVED, "{}", aggregateId)

        verify(inboxService).create(
            recipientId = eq(masterId),
            type = eq(NotificationType.TIP_RECEIVED),
            title = eq("Получены чаевые"),
            body = eq("Вам оставили 300₽ за Haircut"),
            entityId = eq(aggregateId),
            entityType = eq(NotificationEntityType.PAYMENT),
        )
    }
}
