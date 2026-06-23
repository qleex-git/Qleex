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
    private val properties: InventoryProperties,
    private val meterRegistry: MeterRegistry,
    private val clock: Clock,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    @Transactional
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
                costKopecks += item.unitCostKopecks * needed / 1000 // Long arithmetic, divide last
                val before = item.stockMilliunits
                item.stockMilliunits = (before - needed).coerceAtLeast(0)
                item.updatedAt = now
                itemRepository.save(item)
                // Ledger row for the consumption (signed actual delta, may be clamped above 0).
                movementRepository.save(
                    StockMovement(
                        master = item.master,
                        item = item,
                        type = StockMovementType.CONSUMPTION,
                        quantityDeltaMilliunits = item.stockMilliunits - before,
                        balanceAfterMilliunits = item.stockMilliunits,
                        referenceId = bookingId,
                        createdAt = now,
                    ),
                )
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
