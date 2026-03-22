package com.qleex.notifications.push.content

import com.qleex.bot.dto.BookingNotificationData
import com.qleex.retention.dto.RebookReminderEventData
import com.qleex.waitlist.dto.WaitlistNotificationData
import com.qleex.bookings.enums.CancelledBy
import com.qleex.common.outbox.DomainEventType
import com.qleex.common.outbox.RescheduleEventData
import com.qleex.notifications.content.DeepLinkBuilder
import com.qleex.notifications.content.NotificationContentBuilder
import com.qleex.notifications.content.NotificationContentBuilder.RecipientRole
import com.qleex.notifications.push.payload.PushNavigation
import com.qleex.notifications.push.payload.PushPayload
import com.qleex.notifications.push.payload.PushPriority
import org.springframework.stereotype.Service
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.UUID

@Service
class PushContentBuilder(private val deepLinkBuilder: DeepLinkBuilder) {

    fun buildBookingPush(
        type: DomainEventType,
        data: BookingNotificationData,
        role: RecipientRole,
        bookingId: UUID,
    ): PushPayload? {
        val time = formatDateTime(data.startsAt, data.masterTimezone)
        val webUrl = deepLinkBuilder.bookingNotificationLink(role, bookingId)

        val (title, body, priority) = when (type) {
            DomainEventType.BOOKING_CREATED -> Triple(
                "Новая запись",
                "${data.serviceName}, $time",
                PushPriority.HIGH,
            )
            DomainEventType.BOOKING_CONFIRMED -> Triple(
                "Запись подтверждена",
                "${data.serviceName} у ${data.masterDisplayName}, $time",
                PushPriority.HIGH,
            )
            DomainEventType.BOOKING_CANCELLED -> {
                val who = when (data.cancelledBy) {
                    CancelledBy.CLIENT -> "клиентом"
                    CancelledBy.MASTER -> "мастером"
                    CancelledBy.SYSTEM -> "системой"
                    null -> ""
                }
                Triple(
                    "Запись отменена",
                    "${data.serviceName} отменена $who",
                    PushPriority.HIGH,
                )
            }
            DomainEventType.BOOKING_COMPLETED, DomainEventType.AUTO_COMPLETED -> Triple(
                "Визит завершён",
                "${data.serviceName} у ${data.masterDisplayName}",
                PushPriority.NORMAL,
            )
            DomainEventType.REVIEW_CREATED -> Triple(
                "Новый отзыв",
                "Клиент оставил отзыв за ${data.serviceName}",
                PushPriority.NORMAL,
            )
            DomainEventType.REMINDER_24H -> {
                if (role == RecipientRole.CLIENT) Triple(
                    "Запись завтра",
                    "${data.serviceName} у ${data.masterDisplayName}, $time",
                    PushPriority.NORMAL,
                ) else Triple(
                    "Запись завтра",
                    "${data.serviceName}, $time",
                    PushPriority.NORMAL,
                )
            }
            DomainEventType.REMINDER_1H -> {
                if (role == RecipientRole.CLIENT) Triple(
                    "Через 1 час",
                    "${data.serviceName} у ${data.masterDisplayName}",
                    PushPriority.HIGH,
                ) else Triple(
                    "Через 1 час",
                    "${data.serviceName}",
                    PushPriority.HIGH,
                )
            }
            else -> return null
        }

        return PushPayload(
            title = title,
            body = body,
            collapseKey = "booking-$bookingId",
            priority = priority,
            navigation = PushNavigation(
                entityType = "BOOKING",
                entityId = bookingId.toString(),
                webUrl = webUrl,
            ),
        )
    }

    fun buildReschedulePush(
        data: RescheduleEventData,
        role: RecipientRole,
    ): PushPayload {
        val newTime = formatDateTime(data.newStartsAt, data.masterTimezone)
        val webUrl = deepLinkBuilder.bookingNotificationLink(role, data.newBookingId)

        return PushPayload(
            title = "Запись перенесена",
            body = "${data.serviceName} → $newTime",
            collapseKey = "booking-${data.newBookingId}",
            priority = PushPriority.HIGH,
            navigation = PushNavigation(
                entityType = "BOOKING",
                entityId = data.newBookingId.toString(),
                webUrl = webUrl,
            ),
        )
    }

    private fun formatDateTime(instant: Instant, timezone: String): String {
        val zone = try {
            ZoneId.of(timezone)
        } catch (_: Exception) {
            ZoneId.of("UTC")
        }
        return instant.atZone(zone).format(DATE_TIME_FORMATTER)
    }

    fun buildChatPush(data: com.qleex.chat.ChatMessageEventData): PushPayload? {
        val webUrl = deepLinkBuilder.bookingNotificationLink(
            if (data.senderRole == "CLIENT") RecipientRole.MASTER else RecipientRole.CLIENT,
            data.bookingId,
        ) + "&tab=chat"

        return PushPayload(
            title = "\uD83D\uDCAC ${data.senderName}",
            body = data.messagePreview,
            collapseKey = "chat-${data.bookingId}",
            priority = PushPriority.NORMAL,
            navigation = PushNavigation(
                entityType = "BOOKING",
                entityId = data.bookingId.toString(),
                webUrl = webUrl,
            ),
        )
    }

    fun buildRebookPush(data: RebookReminderEventData): PushPayload {
        val slotInfo = data.nextSlotAt?.let { formatDateTime(it, data.masterTimezone) }
        val body = buildList {
            if (!data.serviceName.isNullOrBlank()) add(data.serviceName)
            if (slotInfo != null) add("Ближайшее: $slotInfo")
            add("Записаться?")
        }.joinToString(". ")

        return PushPayload(
            title = "Давно не были у ${data.masterDisplayName}!",
            body = body,
            collapseKey = "rebook-${data.masterProfileId}",
            priority = PushPriority.NORMAL,
            navigation = PushNavigation(
                entityType = "MASTER",
                entityId = data.masterProfileId.toString(),
                webUrl = data.deepLinkUrl,
            ),
        )
    }

    fun buildWaitlistPush(data: WaitlistNotificationData): PushPayload {
        val webUrl = deepLinkBuilder.waitlistBookingLink(
            data.masterProfileId, data.masterSlug, data.desiredDate, data.serviceId,
        )
        return PushPayload(
            title = "Появился свободный слот!",
            body = "${data.serviceName} у ${data.masterDisplayName}, ${data.desiredDate}",
            collapseKey = "waitlist-${data.masterProfileId}-${data.desiredDate}",
            priority = PushPriority.HIGH,
            navigation = PushNavigation(
                entityType = "WAITLIST",
                entityId = data.entryId.toString(),
                webUrl = webUrl,
            ),
        )
    }

    companion object {
        private val DATE_TIME_FORMATTER = DateTimeFormatter.ofPattern("dd.MM HH:mm")
    }
}
