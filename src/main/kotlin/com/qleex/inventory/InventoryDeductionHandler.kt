package com.qleex.inventory

import com.qleex.common.outbox.DomainEventHandler
import com.qleex.common.outbox.DomainEventType
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Component
import java.util.UUID

/**
 * #11 Инкр.2 — deducts BOM materials + records COGS when a booking completes. Purely additive: the
 * outbox fans BOOKING_COMPLETED / AUTO_COMPLETED to every matching handler, so this runs alongside
 * the notification/finalizer handlers without touching the bookings package.
 */
@Component
class InventoryDeductionHandler(
    private val deductionService: InventoryDeductionService,
) : DomainEventHandler {
    private val log = LoggerFactory.getLogger(javaClass)

    override fun supportedTypes() = setOf(DomainEventType.BOOKING_COMPLETED, DomainEventType.AUTO_COMPLETED)

    override fun handle(type: DomainEventType, payload: String) {
        // 3-arg variant carries the booking id as aggregateId.
    }

    override fun handle(type: DomainEventType, payload: String, aggregateId: UUID) {
        try {
            // aggregateId == booking.id for BOOKING_COMPLETED / AUTO_COMPLETED.
            deductionService.deductForBooking(aggregateId)
        } catch (e: Exception) {
            // Best-effort: a missed deduction only slightly understates margin for one booking, and the
            // idempotency guard keeps a later replay safe. Never break the event for sibling handlers.
            log.error("Inventory deduction failed for booking {} ({})", aggregateId, type, e)
        }
    }
}
