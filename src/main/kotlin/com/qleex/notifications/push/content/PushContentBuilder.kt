package com.qleex.notifications.push.content

import com.qleex.bookings.enums.CancelledBy
import com.qleex.bot.dto.BookingNotificationData
import com.qleex.common.outbox.BookingMovedEventData
import com.qleex.common.outbox.DomainEventType
import com.qleex.common.outbox.RescheduleEventData
import com.qleex.notifications.content.DeepLinkBuilder
import com.qleex.notifications.content.NotificationContentBuilder.RecipientRole
import com.qleex.notifications.push.payload.PushNavigation
import com.qleex.notifications.push.payload.PushPayload
import com.qleex.notifications.push.payload.PushPriority
import com.qleex.retention.dto.RebookReminderEventData
import com.qleex.waitlist.dto.WaitlistNotificationData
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
                // 2026-05-22: 1h reminder cadence dropped — 24h push covers the
                // reminder branch alone. Title carries precise date+time so the user
                // doesn't need "Завтра" disambiguation.
                if (role == RecipientRole.CLIENT) Triple(
                    "Напоминание о записи",
                    "${data.serviceName} у ${data.masterDisplayName} · $time",
                    PushPriority.NORMAL,
                ) else Triple(
                    "Напоминание о записи",
                    "${data.serviceName} · $time",
                    PushPriority.NORMAL,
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

    /** MASTER in-place move — client-only push (the master initiated it). */
    fun buildMovePush(data: BookingMovedEventData): PushPayload {
        val newTime = formatDateTime(data.newStartsAt, data.masterTimezone ?: "UTC")
        val webUrl = deepLinkBuilder.bookingNotificationLink(RecipientRole.CLIENT, data.bookingId)

        return PushPayload(
            title = "Запись перенесена",
            body = "${data.serviceName} → $newTime",
            collapseKey = "booking-${data.bookingId}",
            priority = PushPriority.HIGH,
            navigation = PushNavigation(
                entityType = "BOOKING",
                entityId = data.bookingId.toString(),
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
        val recipientRole = if (data.senderRole == "CLIENT") RecipientRole.MASTER else RecipientRole.CLIENT
        // Relationship (pair-chat) thread \u2192 no booking; deep-link to the thread instead.
        val refId = data.bookingId ?: data.threadId
        val webUrl = if (data.bookingId != null) {
            deepLinkBuilder.bookingNotificationLink(recipientRole, data.bookingId) + "&tab=chat"
        } else {
            deepLinkBuilder.threadChatLink(recipientRole, data.threadId)
        }

        return PushPayload(
            title = "\uD83D\uDCAC ${data.senderName}",
            body = data.messagePreview,
            collapseKey = "chat-$refId",
            priority = PushPriority.NORMAL,
            navigation = PushNavigation(
                entityType = if (data.bookingId != null) "BOOKING" else "CHAT_THREAD",
                entityId = refId.toString(),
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
