package com.qleex.inventory

import com.qleex.bookings.repository.BookingRepository
import com.qleex.inventory.entity.MaterialConsumption
import com.qleex.inventory.entity.StockMovement
import com.qleex.inventory.enums.StockMovementType
import com.qleex.inventory.repository.InventoryItemRepository
import com.qleex.inventory.repository.MaterialConsumptionRepository
import com.qleex.inventory.repository.ServiceMaterialRepository
import com.qleex.inventory.repository.StockMovementRepository
import io.micrometer.core.instrument.MeterRegistry
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Propagation
import org.springframework.transaction.annotation.Transactional
import java.time.Clock
import java.time.Instant
import java.util.UUID

/**
 * #11 Инкр.2 — on a completed booking, deduct each rendered service's BOM materials from stock and
 * record a COGS snapshot. **Idempotent** (existsByBookingId — a replayed BookingCompleted never
 * double-deducts) and **flag-gated** (app.inventory.enabled). Stock decrement is clamped at 0 and
 * @Version-guarded; the whole booking deducts in one transaction.
 */
@Service
class InventoryDeductionService(
    private val bookingRepository: BookingRepository,
    private val serviceMaterialRepository: ServiceMaterialRepository,
    private val itemRepository: InventoryItemRepository,
    private val consumptionRepository: MaterialConsumptionRepository,
    private val movementRepository: StockMovementRepository,
    private val lowStockNotifier: LowStockNotifier,
    private val properties: InventoryProperties,
    private val meterRegistry: MeterRegistry,
    private val clock: Clock,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    // REQUIRES_NEW (M2): deduction runs in its OWN transaction, isolated from the
    // outbox per-event transaction and from sibling handlers (notifications, etc.). An
    // @Version optimistic-lock failure here (two bookings consuming the same material
    // completing at once) therefore rolls back only THIS deduction — not the whole
    // event — so InventoryDeductionHandler can retry it without poisoning the outer tx
    // or re-firing sibling handlers. Safe to commit independently because the whole
    // method is idempotent via existsByBookingId (a re-dispatch after the event commits
    // simply skips).
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    fun deductForBooking(bookingId: UUID) {
        if (!properties.enabled) return
        if (consumptionRepository.existsByBookingId(bookingId)) return // already deducted (replay)

        val booking = bookingRepository.findById(bookingId).orElse(null) ?: return
        val masterId = booking.master.id ?: return

        // A combo booking may render the same service more than once → count per service.
        val countByService: Map<UUID, Int> = booking.serviceItems
            .mapNotNull { it.service?.id }
            .groupingBy { it }
            .eachCount()
        if (countByService.isEmpty()) return

        val now = Instant.now(clock)
        for ((serviceId, count) in countByService) {
            val bom = serviceMaterialRepository.findAllByServiceIdWithItem(serviceId)
            if (bom.isEmpty()) continue
            var costKopecks = 0L
            for (sm in bom) {
                val item = sm.inventoryItem
                if (!item.isActive) continue // a deactivated material no longer deducts or costs
                val needed = sm.quantityMilliunits * count
                // COGS uses the recipe quantity (`needed`), NOT the clamped stock delta — a service
                // consumes its BOM regardless of whether tracked stock covered it (under-tracked stock
                // is a stock-tracking gap, not a reason to under-report margin cost). By design.
                costKopecks += item.unitCostKopecks * needed / 1000 // Long arithmetic, divide last
                val before = item.stockMilliunits
                item.stockMilliunits = (before - needed).coerceAtLeast(0)
                item.updatedAt = now
                itemRepository.save(item)
                // Ledger row for the ACTUAL stock change (clamped at 0). Skip when nothing moved
                // (stock already empty) — the COGS row above still records the consumption.
                val actualDelta = item.stockMilliunits - before
                if (actualDelta != 0L) {
                    movementRepository.save(
                        StockMovement(
                            master = item.master,
                            item = item,
                            type = StockMovementType.CONSUMPTION,
                            quantityDeltaMilliunits = actualDelta,
                            balanceAfterMilliunits = item.stockMilliunits,
                            referenceId = bookingId,
                            createdAt = now,
                        ),
                    )
                }
                lowStockNotifier.notifyIfCrossed(item, before)
            }
            consumptionRepository.save(
                MaterialConsumption(
                    bookingId = bookingId,
                    masterId = masterId,
                    serviceId = serviceId,
                    materialCostKopecks = costKopecks,
                    consumedAt = now,
                ),
            )
            meterRegistry.counter("inventory.deducted").increment()
            log.debug("Deducted materials for booking {} service {} — COGS {} kopecks", bookingId, serviceId, costKopecks)
        }
    }
}
