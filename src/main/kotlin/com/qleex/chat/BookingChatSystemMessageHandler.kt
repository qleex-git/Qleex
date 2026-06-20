package com.qleex.chat

import com.qleex.bot.dto.BookingNotificationData
import com.qleex.chat.enums.ChatMessageVisibility
import com.qleex.common.outbox.DomainEventHandler
import com.qleex.common.outbox.DomainEventType
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Component
import tools.jackson.databind.ObjectMapper
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.UUID

/**
 * Turns the booking lifecycle into a chat timeline. Separate from [com.qleex.common.outbox.BookingNotificationHandler]
 * (which sends Telegram) — the outbox dispatcher fans each event to BOTH. On creation it posts a
 * MASTER_ONLY "new request" card (the client must never see it); confirmation / cancellation /
 * completion / reminder post ALL-visible cards. Cards are idempotent under outbox retry via a
 * deterministic per-(eventType, booking) clientMessageId, and are silent (no ChatMessageSent) so
 * they don't double-notify on top of the Telegram/push the notification handler already sends.
 */
@Component
class BookingChatSystemMessageHandler(
    private val chatService: ChatService,
    private val objectMapper: ObjectMapper,
) : DomainEventHandler {

    private val log = LoggerFactory.getLogger(BookingChatSystemMessageHandler::class.java)

    override fun supportedTypes() = setOf(
        DomainEventType.BOOKING_CREATED,
        DomainEventType.BOOKING_CONFIRMED,
        DomainEventType.BOOKING_CANCELLED,
        DomainEventType.BOOKING_COMPLETED,
        DomainEventType.AUTO_COMPLETED,
        DomainEventType.REMINDER_24H,
    )

    override fun handle(type: DomainEventType, payload: String) = handle(type, payload, UUID(0, 0))

    override fun handle(type: DomainEventType, payload: String, outboxEventId: UUID) {
        val data = objectMapper.readValue(payload, BookingNotificationData::class.java)
        val bookingId = data.bookingId ?: return

        val (text, visibility) = when (type) {
            DomainEventType.BOOKING_CREATED ->
                "🔔 Новая заявка на запись: ${data.serviceName}, ${formatWhen(data.startsAt, data.masterTimezone)}. " +
                    "Подтвердите запись или откройте карточку клиента." to ChatMessageVisibility.MASTER_ONLY
            DomainEventType.BOOKING_CONFIRMED ->
                "✅ Запись подтверждена: ${data.serviceName}, ${formatWhen(data.startsAt, data.masterTimezone)}." to ChatMessageVisibility.ALL
            DomainEventType.BOOKING_CANCELLED ->
                "❌ Запись отменена: ${data.serviceName}, ${formatWhen(data.startsAt, data.masterTimezone)}." to ChatMessageVisibility.ALL
            DomainEventType.BOOKING_COMPLETED, DomainEventType.AUTO_COMPLETED ->
                "🎉 Запись завершена: ${data.serviceName}." to ChatMessageVisibility.ALL
            DomainEventType.REMINDER_24H ->
                "⏰ Напоминание: запись завтра — ${data.serviceName}, ${formatWhen(data.startsAt, data.masterTimezone)}." to ChatMessageVisibility.ALL
            else -> return
        }

        // Deterministic per-(eventType, booking) id → idempotent across outbox retries.
        val clientMessageId = UUID.nameUUIDFromBytes("chat-sys:${type.name}:$bookingId".toByteArray())
        val posted = chatService.postSystemMessageByBookingId(bookingId, text, visibility, clientMessageId)
        if (!posted) log.warn("chat system card skipped — booking {} not found ({})", bookingId, type)
    }

    private fun formatWhen(at: Instant, tz: String): String {
        val zone = runCatching { ZoneId.of(tz) }.getOrDefault(ZoneId.of("UTC"))
        return DATE_FMT.withZone(zone).format(at)
    }

    private companion object {
        val DATE_FMT: DateTimeFormatter = DateTimeFormatter.ofPattern("d MMM, HH:mm", Locale.of("ru"))
    }
}
