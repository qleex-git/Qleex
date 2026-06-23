package com.qleex.common.outbox

import com.qleex.bookings.enums.CancelledBy
import com.qleex.bot.dto.BookingNotificationData
import com.qleex.common.outbox.BookingMovedEventData
import com.qleex.common.outbox.RescheduleEventData
import com.qleex.notifications.InboxNotificationService
import com.qleex.notifications.enums.NotificationEntityType
import com.qleex.notifications.enums.NotificationType
import com.qleex.payments.PaymentDisplayFormatter
import com.qleex.payments.dto.TipEventData
import com.qleex.reviews.dto.ReviewReplyEventData
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Component
import tools.jackson.databind.ObjectMapper
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.UUID

/**
 * Writes in-app inbox notifications from domain events.
 *
 * **`entityId` is read from the event PAYLOAD, never from the handler's third argument.** The
 * dispatcher passes the OUTBOX EVENT id there (a generated UUID, NOT the aggregate id — see
 * [DomainEventHandler] and `OutboxProcessingService`); using it as `entityId` made every inbox
 * deep-link (`/bookings?open=<id>`, `/tickets/<id>`) target a non-existent entity. Each payload DTO
 * carries its real entity id (`BookingNotificationData.bookingId`, `TipEventData.bookingId`,
 * `TicketEventData.ticketId`, …) which is what the FE `resolveNotificationTarget` navigates by.
 */
@Component
class NotificationInboxHandler(
    private val inboxService: InboxNotificationService,
    private val objectMapper: ObjectMapper,
) : DomainEventHandler {

    private val log = LoggerFactory.getLogger(NotificationInboxHandler::class.java)

    override fun supportedTypes() = setOf(
        DomainEventType.BOOKING_CREATED,
        DomainEventType.BOOKING_CONFIRMED,
        DomainEventType.BOOKING_CANCELLED,
        DomainEventType.BOOKING_COMPLETED,
        DomainEventType.BOOKING_NO_SHOW,
        DomainEventType.BOOKING_RESCHEDULED,
        DomainEventType.BOOKING_MOVED,
        DomainEventType.AUTO_NO_SHOW,
        DomainEventType.AUTO_COMPLETED,
        DomainEventType.REMINDER_24H,
        DomainEventType.REVIEW_CREATED,
        DomainEventType.REVIEW_REPLY,
        DomainEventType.TICKET_REPLY_ADDED,
        DomainEventType.TICKET_RESOLVED,
        DomainEventType.TICKET_REOPENED,
        DomainEventType.TIP_RECEIVED,
    )

    override fun handle(type: DomainEventType, payload: String) {
        // 3-arg variant preferred; this fallback should not be called
    }

    override fun handle(type: DomainEventType, payload: String, outboxEventId: UUID) {
        try {
            when (type) {
                DomainEventType.BOOKING_CREATED,
                DomainEventType.BOOKING_CONFIRMED,
                DomainEventType.BOOKING_CANCELLED,
                DomainEventType.BOOKING_COMPLETED,
                DomainEventType.BOOKING_NO_SHOW,
                DomainEventType.AUTO_NO_SHOW,
                DomainEventType.AUTO_COMPLETED,
                DomainEventType.REMINDER_24H,
                DomainEventType.REVIEW_CREATED -> handleBookingEvent(type, payload)

                DomainEventType.BOOKING_RESCHEDULED -> handleRescheduleEvent(payload)

                DomainEventType.BOOKING_MOVED -> handleMoveEvent(payload)

                DomainEventType.REVIEW_REPLY -> handleReviewEvent(payload)

                DomainEventType.TICKET_REPLY_ADDED,
                DomainEventType.TICKET_RESOLVED,
                DomainEventType.TICKET_REOPENED -> handleTicketEvent(type, payload)

                DomainEventType.TIP_RECEIVED -> handleTipEvent(payload)

                else -> {}
            }
        } catch (e: Exception) {
            log.error("Failed to create inbox notification for {} (outbox event {}): {}", type, outboxEventId, e.message)
        }
    }

    private fun handleBookingEvent(type: DomainEventType, payload: String) {
        val data = objectMapper.readValue(payload, BookingNotificationData::class.java)
        val bookingId = data.bookingId
        val timeFormatted = formatTime(data)
        val price = PaymentDisplayFormatter.priceSuffix(data.priceKopecks)
        val notifType = NotificationType.valueOf(type.name)

        when (type) {
            DomainEventType.BOOKING_CREATED -> inboxService.create(
                recipientId = data.masterId,
                type = notifType,
                title = "Новая запись",
                body = "${data.serviceName} — $timeFormatted$price",
                entityId = bookingId,
                entityType = NotificationEntityType.BOOKING,
            )

            DomainEventType.BOOKING_CONFIRMED -> inboxService.create(
                recipientId = data.clientId,
                type = notifType,
                title = "Запись подтверждена",
                body = "${data.serviceName} подтверждён$price",
                entityId = bookingId,
                entityType = NotificationEntityType.BOOKING,
            )

            DomainEventType.BOOKING_CANCELLED -> {
                val recipientId = if (data.cancelledBy == CancelledBy.CLIENT) data.masterId else data.clientId
                inboxService.create(
                    recipientId = recipientId,
                    type = notifType,
                    title = "Запись отменена",
                    body = "${data.serviceName} — $timeFormatted$price",
                    entityId = bookingId,
                    entityType = NotificationEntityType.BOOKING,
                )
            }

            DomainEventType.BOOKING_COMPLETED, DomainEventType.AUTO_COMPLETED -> inboxService.create(
                recipientId = data.clientId,
                type = notifType,
                title = "Визит завершён",
                body = "${data.serviceName} у ${data.masterDisplayName}$price",
                entityId = bookingId,
                entityType = NotificationEntityType.BOOKING,
            )

            DomainEventType.BOOKING_NO_SHOW -> inboxService.create(
                recipientId = data.masterId,
                type = notifType,
                title = "Клиент не пришёл",
                body = "${data.serviceName} — $timeFormatted",
                entityId = bookingId,
                entityType = NotificationEntityType.BOOKING,
            )

            DomainEventType.AUTO_NO_SHOW -> inboxService.create(
                recipientId = data.masterId,
                type = notifType,
                title = "Автоматическая неявка",
                body = "${data.serviceName} — $timeFormatted",
                entityId = bookingId,
                entityType = NotificationEntityType.BOOKING,
            )

            DomainEventType.REMINDER_24H -> {
                inboxService.create(
                    recipientId = data.clientId,
                    type = notifType,
                    title = "Напоминание о записи",
                    body = "$timeFormatted — у ${data.masterDisplayName}",
                    entityId = bookingId,
                    entityType = NotificationEntityType.BOOKING,
                )
                inboxService.create(
                    recipientId = data.masterId,
                    type = notifType,
                    title = "Напоминание о записи",
                    body = "${data.serviceName} — $timeFormatted",
                    entityId = bookingId,
                    entityType = NotificationEntityType.BOOKING,
                )
            }

            DomainEventType.REVIEW_CREATED -> inboxService.create(
                recipientId = data.masterId,
                type = notifType,
                title = "Новый отзыв",
                body = "Клиент оставил отзыв за ${data.serviceName}",
                entityId = bookingId,
                entityType = NotificationEntityType.BOOKING,
            )

            else -> {}
        }
    }

    private fun handleRescheduleEvent(payload: String) {
        val data = objectMapper.readValue(payload, RescheduleEventData::class.java)
        val zone = try { ZoneId.of(data.masterTimezone) } catch (_: Exception) { ZoneId.of("UTC") }
        val newTime = data.newStartsAt.atZone(zone).format(TIME_FORMATTER)
        inboxService.create(
            recipientId = data.masterId,
            type = NotificationType.BOOKING_RESCHEDULED,
            title = "Запись перенесена",
            body = "${data.serviceName} — $newTime",
            entityId = data.newBookingId,
            entityType = NotificationEntityType.BOOKING,
        )
        inboxService.create(
            recipientId = data.clientId,
            type = NotificationType.BOOKING_RESCHEDULED,
            title = "Запись перенесена",
            body = "${data.serviceName} у ${data.masterDisplayName} — $newTime",
            entityId = data.newBookingId,
            entityType = NotificationEntityType.BOOKING,
        )
    }

    /**
     * MASTER in-place move — only the CLIENT gets an inbox entry (the master did it), and only
     * if notifyClient. Reuses the BOOKING_RESCHEDULED user-facing type (same "time changed" copy).
     */
    private fun handleMoveEvent(payload: String) {
        val data = objectMapper.readValue(payload, BookingMovedEventData::class.java)
        val clientId = data.clientId
        if (!data.notifyClient || clientId == null) return
        val zone = try { ZoneId.of(data.masterTimezone ?: "UTC") } catch (_: Exception) { ZoneId.of("UTC") }
        val newTime = data.newStartsAt.atZone(zone).format(TIME_FORMATTER)
        inboxService.create(
            recipientId = clientId,
            type = NotificationType.BOOKING_RESCHEDULED,
            title = "Запись перенесена",
            body = "${data.serviceName} у ${data.masterDisplayName} — $newTime",
            entityId = data.bookingId,
            entityType = NotificationEntityType.BOOKING,
        )
    }

    private fun handleReviewEvent(payload: String) {
        val data = objectMapper.readValue(payload, ReviewReplyEventData::class.java)
        inboxService.create(
            recipientId = data.clientId,
            type = NotificationType.REVIEW_REPLY,
            title = "Мастер ответил на отзыв",
            body = "${data.masterDisplayName} ответил на ваш отзыв",
            entityId = data.reviewId,
            entityType = NotificationEntityType.REVIEW,
        )
    }

    private fun handleTicketEvent(type: DomainEventType, payload: String) {
        val data = objectMapper.readValue(payload, TicketEventData::class.java)
        val notifType = NotificationType.valueOf(type.name)
        val subjectSnippet = data.subject?.take(50) ?: "Обращение #${data.ticketId.toString().take(8)}"

        val (title, body) = when (type) {
            DomainEventType.TICKET_REPLY_ADDED -> "Ответ на обращение" to subjectSnippet
            DomainEventType.TICKET_RESOLVED -> "Обращение решено" to subjectSnippet
            DomainEventType.TICKET_REOPENED -> "Обращение переоткрыто" to subjectSnippet
            else -> return
        }

        inboxService.create(
            recipientId = data.authorId,
            type = notifType,
            title = title,
            body = body,
            entityId = data.ticketId,
            entityType = NotificationEntityType.TICKET,
        )
    }

    private fun handleTipEvent(payload: String) {
        val data = objectMapper.readValue(payload, TipEventData::class.java)
        inboxService.create(
            recipientId = data.masterId,
            type = NotificationType.TIP_RECEIVED,
            title = "Получены чаевые",
            body = "Вам оставили ${data.amountRubles}₽ за ${data.serviceName}",
            entityId = data.bookingId,
            entityType = NotificationEntityType.PAYMENT,
        )
    }

    private fun formatTime(data: BookingNotificationData): String {
        val zone = try {
            ZoneId.of(data.masterTimezone)
        } catch (_: Exception) {
            ZoneId.of("UTC")
        }
        return data.startsAt.atZone(zone).format(TIME_FORMATTER)
    }

    companion object {
        private val TIME_FORMATTER = DateTimeFormatter.ofPattern("dd.MM HH:mm")
    }
}
