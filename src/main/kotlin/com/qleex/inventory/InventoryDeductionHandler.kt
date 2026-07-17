package com.qleex.inventory

import com.qleex.bot.dto.BookingNotificationData
import com.qleex.common.outbox.DomainEventHandler
import com.qleex.common.outbox.DomainEventType
import org.slf4j.LoggerFactory
import org.springframework.dao.OptimisticLockingFailureException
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
            deductWithOptimisticLockRetry(bookingId, type, outboxEventId)
        } catch (e: Exception) {
            // Best-effort for non-retryable failures: a missed deduction only slightly understates margin
            // for one booking, and the idempotency guard keeps a later replay safe. Never break the event
            // for sibling handlers.
            log.error("Inventory deduction failed for {} (outbox event {})", type, outboxEventId, e)
        }
    }

    /**
     * M2 — retry the deduction on an [OptimisticLockingFailureException]. Two bookings that consume the
     * same material completing in overlapping transactions race on the item's @Version; the loser used to
     * throw here and be silently swallowed, permanently losing the stock/COGS deduction (the idempotency
     * guard then also blocked a manual replay). Because [InventoryDeductionService.deductForBooking] is
     * REQUIRES_NEW, each attempt runs in a fresh transaction, so a bounded retry resolves the contention
     * without touching the outbox event or sibling handlers. After the budget is exhausted we fall through
     * to the caller's best-effort log (a persistently-contended item is vanishingly unlikely and still
     * only understates one booking's margin).
     */
    private fun deductWithOptimisticLockRetry(bookingId: UUID, type: DomainEventType, outboxEventId: UUID) {
        var attempt = 0
        while (true) {
            try {
                deductionService.deductForBooking(bookingId)
                return
            } catch (e: OptimisticLockingFailureException) {
                attempt++
                if (attempt >= MAX_OPTIMISTIC_LOCK_ATTEMPTS) {
                    log.error(
                        "Inventory deduction gave up after {} optimistic-lock retries for {} (outbox event {})",
                        attempt, type, outboxEventId, e,
                    )
                    return
                }
                log.warn(
                    "Inventory deduction hit optimistic-lock contention (attempt {}/{}) for {} — retrying",
                    attempt, MAX_OPTIMISTIC_LOCK_ATTEMPTS, type,
                )
            }
        }
    }

    private companion object {
        const val MAX_OPTIMISTIC_LOCK_ATTEMPTS = 3
    }
}
