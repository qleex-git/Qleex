package com.qleex.referral

import com.qleex.bot.dto.BookingNotificationData
import com.qleex.common.outbox.DomainEventHandler
import com.qleex.common.outbox.DomainEventType
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Component
import tools.jackson.databind.ObjectMapper
import java.util.UUID

/**
 * Триггер награды. Подписан на тот же outbox-фанаут, что и
 * `InventoryDeductionHandler` — никакого шедулера и никакой врезки в
 * `BookingService`: завершение записи уже публикует
 * `DomainEvent.BookingCompleted` / `AutoCompleted`, а диспетчер разносит
 * событие всем подходящим хендлерам.
 *
 * `bookingId` берётся из ПОЛЕЗНОЙ НАГРУЗКИ, а не из третьего аргумента —
 * там лежит id outbox-события (см. [DomainEventHandler]), не брони.
 */
@Component
class ReferralRewardHandler(
    private val referralService: ReferralService,
    private val objectMapper: ObjectMapper,
) : DomainEventHandler {
    private val log = LoggerFactory.getLogger(javaClass)

    override fun supportedTypes() = setOf(DomainEventType.BOOKING_COMPLETED, DomainEventType.AUTO_COMPLETED)

    override fun handle(type: DomainEventType, payload: String) {
        // Unused — the dispatcher always invokes the 3-arg overload below.
    }

    override fun handle(type: DomainEventType, payload: String, outboxEventId: UUID) {
        try {
            val bookingId = objectMapper.readValue(payload, BookingNotificationData::class.java).bookingId
            if (bookingId == null) {
                log.warn("Referral reward skipped — no bookingId in {} payload (legacy event {})", type, outboxEventId)
                return
            }
            referralService.onBookingCompleted(bookingId)
        } catch (e: Exception) {
            // Best-effort: a missed reward is recoverable (the referral stays ATTRIBUTED
            // and the next completed booking re-triggers it). Never break the event for
            // sibling handlers — notifications and inventory ride the same fanout.
            log.error("Referral reward failed for {} (outbox event {})", type, outboxEventId, e)
        }
    }
}
