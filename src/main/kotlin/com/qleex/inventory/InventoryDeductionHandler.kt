package com.qleex.inventory

import com.qleex.bot.dto.BookingNotificationData
import com.qleex.common.outbox.DomainEventHandler
import com.qleex.common.outbox.DomainEventType
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Component
import tools.jackson.databind.ObjectMapper
import java.util.UUID

/**
 * #11 Инкр.2 — deducts BOM materials + records COGS when a booking completes. Purely additive: the
 * outbox fans BOOKING_COMPLETED / AUTO_COMPLETED to every matching handler, so this runs alongside
 * the notification/finalizer handlers without touching the bookings package.
 *
 * The booking id comes from the event **payload** (`BookingNotificationData.bookingId`), NOT from the
 * handler's third argument: the dispatcher passes the OUTBOX EVENT id there (see [DomainEventHandler]
 * and `OutboxProcessingService`), a generated UUID unrelated to the booking — calling `deductForBooking`
 * with it would silently no-op (`findById` misses). `bookingId` is nullable only for legacy in-flight
 * events emitted before it was added to the payload; those are skipped.
 */
@Component
class InventoryDeductionHandler(
    private val deductionService: InventoryDeductionService,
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
                log.warn("Inventory deduction skipped — no bookingId in {} payload (legacy event {})", type, outboxEventId)
                return
            }
            deductionService.deductForBooking(bookingId)
        } catch (e: Exception) {
            // Best-effort: a missed deduction only slightly understates margin for one booking, and the
            // idempotency guard keeps a later replay safe. Never break the event for sibling handlers.
            log.error("Inventory deduction failed for {} (outbox event {})", type, outboxEventId, e)
        }
    }
}
