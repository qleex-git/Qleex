package com.qleex.notifications.content

import com.qleex.bookings.enums.CancelledBy
import com.qleex.bot.dto.BookingNotificationData
import com.qleex.common.outbox.DomainEventType
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Component

/**
 * Phase C3.7 — extracted from NotificationContentBuilder.
 *
 * SMS body composer for booking-family events. Returns null for events
 * that don't have an SMS counterpart (covered only by email + push).
 *
 * Each branch enforces the 160-char SMS budget via a WARN log on overrun;
 * delivery still proceeds (a 161-char SMS is preferable to a silent drop).
 */
@Component
class BookingSmsContentBuilder(private val pipeline: NotificationRenderPipeline) {

    private val log = LoggerFactory.getLogger(BookingSmsContentBuilder::class.java)

    fun buildSms(
        type: DomainEventType,
        data: BookingNotificationData,
        role: NotificationContentBuilder.RecipientRole,
    ): NotificationContentBuilder.SmsContent? {
        val time = pipeline.formatDateTime(data.startsAt, data.masterTimezone)
        val text = when (type) {
            DomainEventType.BOOKING_CONFIRMED -> {
                if (role == NotificationContentBuilder.RecipientRole.CLIENT) {
                    "Qleex: запись подтверждена. ${data.serviceName}, $time"
                } else {
                    return null
                }
            }
            DomainEventType.BOOKING_CANCELLED -> {
                val who = when (data.cancelledBy) {
                    CancelledBy.CLIENT -> "клиентом"
                    CancelledBy.MASTER -> "мастером"
                    CancelledBy.SYSTEM -> "системой"
                    null -> ""
                }
                "Qleex: запись отменена $who. ${data.serviceName}, $time"
            }
            DomainEventType.REMINDER_24H -> {
                // 2026-05-22: 1h reminder cadence dropped — 24h SMS now covers
                // the reminder branch. `time` carries precise date+time
                // (dd.MM.yyyy HH:mm format) — no relative-time prefix.
                if (role == NotificationContentBuilder.RecipientRole.CLIENT) {
                    "Qleex: напоминание о записи $time. ${data.serviceName} у ${data.masterDisplayName}"
                } else {
                    "Qleex: напоминание о записи $time. ${data.serviceName}"
                }
            }
            else -> return null
        }
        if (text.length > 160) {
            log.warn("SMS exceeds 160 chars ({} chars): eventType={}", text.length, type)
        }
        return NotificationContentBuilder.SmsContent(text)
    }
}
