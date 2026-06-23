package com.qleex.inventory

import com.qleex.common.exception.BusinessRuleException
import com.qleex.common.exception.NotFoundException
import com.qleex.inventory.dto.AdjustStockDto
import com.qleex.inventory.dto.InventoryItemDto
import com.qleex.inventory.dto.ReceiveStockDto
import com.qleex.inventory.dto.RetailSaleDto
import com.qleex.inventory.dto.SellRetailDto
import com.qleex.inventory.dto.ServiceMaterialDto
import com.qleex.inventory.dto.SetServiceMaterialsDto
import com.qleex.inventory.dto.StockMovementDto
import com.qleex.inventory.dto.SupplierDto
import com.qleex.inventory.dto.UpsertInventoryItemDto
import com.qleex.inventory.dto.UpsertSupplierDto
import com.qleex.inventory.entity.InventoryItem
import com.qleex.inventory.entity.RetailSale
import com.qleex.inventory.entity.ServiceMaterial
import com.qleex.inventory.entity.StockMovement
import com.qleex.inventory.entity.Supplier
import com.qleex.inventory.enums.StockMovementType
import com.qleex.inventory.repository.InventoryItemRepository
import com.qleex.inventory.repository.RetailSaleRepository
import com.qleex.inventory.repository.ServiceMaterialRepository
import com.qleex.inventory.repository.StockMovementRepository
import com.qleex.inventory.repository.SupplierRepository
import com.qleex.masters.entity.MasterProfile
import com.qleex.masters.entity.MasterService
import com.qleex.masters.repository.MasterProfileRepository
import com.qleex.masters.repository.MasterServiceRepository
import com.qleex.users.entity.User
import org.springframework.data.domain.PageRequest
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID

/**
 * #11 Инкр.1 — master-facing CRUD for inventory materials + per-service Bill-of-Materials.
 * Everything is master-scoped (a master only ever sees/edits their own items and their own services'
 * BOMs) and gated by [InventoryProperties.enabled] (404 when off). No deduction here — that's Инкр.2.
 */
@Service
class InventoryService(
    private val itemRepository: InventoryItemRepository,
    private val materialRepository: ServiceMaterialRepository,
    private val masterProfileRepository: MasterProfileRepository,
    private val masterServiceRepository: MasterServiceRepository,
    private val movementRepository: StockMovementRepository,
    private val supplierRepository: SupplierRepository,
    private val retailSaleRepository: RetailSaleRepository,
    private val lowStockNotifier: LowStockNotifier,
    private val properties: InventoryProperties,
) {

    @Transactional(readOnly = true)
    fun listItems(user: User): List<InventoryItemDto> =
        itemRepository.findAllByMasterIdAndIsActiveTrueOrderByNameAsc(masterId(user))
            .map { InventoryItemDto.from(it) }

    @Transactional
    fun createItem(user: User, dto: UpsertInventoryItemDto): InventoryItemDto {
        val master = masterProfile(user)
        val saved = itemRepository.save(
            InventoryItem(
                master = master,
                name = dto.name.trim(),
                unit = dto.unit.trim(),
                unitCostKopecks = dto.unitCostKopecks,
                stockMilliunits = dto.stockMilliunits,
                lowStockThresholdMilliunits = dto.lowStockThresholdMilliunits,
                reorderPointMilliunits = dto.reorderPointMilliunits,
                expiresAt = dto.expiresAt,
            ),
        )
        // Opening-balance ledger row so the stock ledger is complete (balance == Σ movement deltas).
        if (saved.stockMilliunits > 0L) {
            recordMovement(saved, StockMovementType.ADJUSTMENT, saved.stockMilliunits, dto.unitCostKopecks, null, null, "Начальный остаток")
        }
        return InventoryItemDto.from(saved)
    }

    @Transactional
    fun updateItem(user: User, id: UUID, dto: UpsertInventoryItemDto): InventoryItemDto {
        val item = ownedItem(id, masterId(user))
        item.name = dto.name.trim()
        item.unit = dto.unit.trim()
        item.unitCostKopecks = dto.unitCostKopecks
        // NOTE: stockMilliunits is NOT updated here — on-hand stock is ledger-controlled and may only
        // change via receiveStock / adjustStock (which write a StockMovement). Letting PUT set it would
        // bypass the ledger (and could erase an over-consumption with no audit trace). dto.stockMilliunits
        // is honoured only on createItem (opening balance).
        item.lowStockThresholdMilliunits = dto.lowStockThresholdMilliunits
        item.reorderPointMilliunits = dto.reorderPointMilliunits
        item.expiresAt = dto.expiresAt
        item.updatedAt = Instant.now()
        return InventoryItemDto.from(itemRepository.save(item))
    }

    /** Приёмка/закуп — add stock; an optional unit cost blends into the weighted-average cost. */
    @Transactional
    fun receiveStock(user: User, id: UUID, dto: ReceiveStockDto): InventoryItemDto {
        val mid = masterId(user)
        val item = ownedItem(id, mid)
        val supplier = dto.supplierId?.let { ownedSupplier(it, mid) } // resolved + ownership-checked
        if (dto.unitCostKopecks != null) {
            item.unitCostKopecks =
                weightedAverageCost(item.stockMilliunits, item.unitCostKopecks, dto.quantityMilliunits, dto.unitCostKopecks)
        }
        item.stockMilliunits += dto.quantityMilliunits
        item.updatedAt = Instant.now()
        itemRepository.save(item)
        recordMovement(item, StockMovementType.RECEIPT, dto.quantityMilliunits, dto.unitCostKopecks, null, supplier, dto.note)
        return InventoryItemDto.from(item)
    }

    // --- Suppliers / поставщики ---

    @Transactional(readOnly = true)
    fun listSuppliers(user: User): List<SupplierDto> =
        supplierRepository.findAllByMasterIdAndIsActiveTrueOrderByNameAsc(masterId(user)).map { SupplierDto.from(it) }

    @Transactional
    fun createSupplier(user: User, dto: UpsertSupplierDto): SupplierDto {
        val master = masterProfile(user)
        val saved = supplierRepository.save(
            Supplier(master = master, name = dto.name.trim(), contact = dto.contact?.trim(), note = dto.note?.trim()),
        )
        return SupplierDto.from(saved)
    }

    @Transactional
    fun updateSupplier(user: User, id: UUID, dto: UpsertSupplierDto): SupplierDto {
        val supplier = ownedSupplier(id, masterId(user))
        supplier.name = dto.name.trim()
        supplier.contact = dto.contact?.trim()
        supplier.note = dto.note?.trim()
        return SupplierDto.from(supplierRepository.save(supplier))
    }

    @Transactional
    fun deleteSupplier(user: User, id: UUID) {
        // Soft delete — existing RECEIPT movements keep their supplier_id (FK ON DELETE SET NULL only
        // fires on a hard delete, which we never do).
        val supplier = ownedSupplier(id, masterId(user))
        supplier.isActive = false
        supplierRepository.save(supplier)
    }

    /** Purchase history (RECEIPT movements) for one supplier, newest first. Capped at 200. */
    @Transactional(readOnly = true)
    fun supplierPurchases(user: User, supplierId: UUID): List<StockMovementDto> {
        val mid = masterId(user)
        ownedSupplier(supplierId, mid) // ownership check
        return movementRepository.findRecentByMasterAndSupplier(mid, supplierId, PageRequest.of(0, 200))
            .map { StockMovementDto.from(it) }
    }

    /** Корректировка/инвентаризация — set on-hand stock to an absolute value; records the signed delta. */
    @Transactional
    fun adjustStock(user: User, id: UUID, dto: AdjustStockDto): InventoryItemDto {
        val item = ownedItem(id, masterId(user))
        val delta = dto.newStockMilliunits - item.stockMilliunits
        item.stockMilliunits = dto.newStockMilliunits
        item.updatedAt = Instant.now()
        itemRepository.save(item)
        if (delta != 0L) { // a no-op adjustment writes no ledger row
            recordMovement(item, StockMovementType.ADJUSTMENT, delta, null, null, null, dto.note)
        }
        return InventoryItemDto.from(item)
    }

    /** Stock-movement history (newest first), all items or one item. Capped at 200. */
    @Transactional(readOnly = true)
    fun listMovements(user: User, itemId: UUID?): List<StockMovementDto> {
        val mid = masterId(user)
        val page = PageRequest.of(0, 200)
        val movements = if (itemId != null) {
            ownedItem(itemId, mid) // ownership check
            movementRepository.findRecentByMasterAndItem(mid, itemId, page)
        } else {
            movementRepository.findRecentByMaster(mid, page)
        }
        return movements.map { StockMovementDto.from(it) }
    }

    /** Active items at or below their low-stock threshold (threshold set). */
    @Transactional(readOnly = true)
    fun lowStockItems(user: User): List<InventoryItemDto> =
        itemRepository.findLowStock(masterId(user)).map { InventoryItemDto.from(it) }

    /** Items needing attention: low-stock OR at/below reorder point OR expiring within [expiryDays]. */
    @Transactional(readOnly = true)
    fun attentionItems(user: User, expiryDays: Long): List<InventoryItemDto> {
        val cutoff = Instant.now().plus(expiryDays.coerceIn(0, 365), ChronoUnit.DAYS)
        return itemRepository.findNeedingAttention(masterId(user), cutoff).map { InventoryItemDto.from(it) }
    }

    /** Retail product sale — − stock (SALE movement) + a revenue row that feeds the master's income. */
    @Transactional
    fun sellRetail(user: User, id: UUID, dto: SellRetailDto): RetailSaleDto {
        val item = ownedItem(id, masterId(user))
        // total = price-per-unit × qty-in-milliunits / 1000 (1 unit = 1000 milliunits). Long, divide last.
        val total = dto.unitPriceKopecks * dto.quantityMilliunits / 1000
        val before = item.stockMilliunits
        item.stockMilliunits = (before - dto.quantityMilliunits).coerceAtLeast(0) // clamp like consumption
        item.updatedAt = Instant.now()
        itemRepository.save(item)
        val sale = retailSaleRepository.save(
            RetailSale(
                master = item.master,
                item = item,
                quantityMilliunits = dto.quantityMilliunits,
                unitPriceKopecks = dto.unitPriceKopecks,
                totalKopecks = total,
                clientId = dto.clientId,
            ),
        )
        val actualDelta = item.stockMilliunits - before
        if (actualDelta != 0L) {
            recordMovement(item, StockMovementType.SALE, actualDelta, null, sale.id, null, null)
        }
        lowStockNotifier.notifyIfCrossed(item, before)
        return RetailSaleDto.from(sale)
    }

    /** Retail sales history (newest first). Capped at 200. */
    @Transactional(readOnly = true)
    fun listSales(user: User): List<RetailSaleDto> =
        retailSaleRepository.findRecentByMaster(masterId(user), PageRequest.of(0, 200)).map { RetailSaleDto.from(it) }

    @Transactional
    fun deleteItem(user: User, id: UUID) {
        // Soft delete — keeps the record (and any BOM/consumption references) intact.
        val item = ownedItem(id, masterId(user))
        item.isActive = false
        itemRepository.save(item)
    }

    @Transactional(readOnly = true)
    fun getServiceMaterials(user: User, serviceId: UUID): List<ServiceMaterialDto> {
        ownedService(serviceId, masterId(user))
        return materialRepository.findAllByServiceIdWithItem(serviceId).map { ServiceMaterialDto.from(it) }
    }

    @Transactional
    fun setServiceMaterials(user: User, serviceId: UUID, dto: SetServiceMaterialsDto): List<ServiceMaterialDto> {
        val master = masterProfile(user)
        val service = ownedService(serviceId, master.id!!)
        // Resolve + ownership-check each referenced item; dedupe by item (last quantity wins) so a
        // duplicate line can't violate uq_service_materials_service_item on re-insert.
        val byItem: Map<UUID, Pair<InventoryItem, Long>> = dto.materials.associate { line ->
            val item = ownedItem(line.inventoryItemId, master.id!!) {
                BusinessRuleException("Материал не найден или не принадлежит вам")
            }
            line.inventoryItemId to (item to line.quantityMilliunits)
        }
        materialRepository.deleteAllByServiceId(serviceId)
        // Flush the DELETE before the re-inserts — without this, Hibernate orders INSERTs by entity type
        // and can run them before the bulk DELETE, violating uq_service_materials_service_item.
        materialRepository.flush()
        byItem.values.forEach { (item, qty) ->
            materialRepository.save(ServiceMaterial(service = service, inventoryItem = item, quantityMilliunits = qty))
        }
        return materialRepository.findAllByServiceIdWithItem(serviceId).map { ServiceMaterialDto.from(it) }
    }

    private fun masterProfile(user: User): MasterProfile {
        if (!properties.enabled) throw notFound()
        return masterProfileRepository.findByUserId(requireNotNull(user.id)) ?: throw notFound()
    }

    private fun masterId(user: User): UUID = masterProfile(user).id!!

    private fun ownedItem(id: UUID, masterId: UUID, onMissing: () -> RuntimeException = { notFound() }): InventoryItem =
        itemRepository.findByIdAndMasterId(id, masterId) ?: throw onMissing()

    private fun ownedService(serviceId: UUID, masterId: UUID): MasterService =
        // Ownership-scoped query — avoids a LAZY `service.master` proxy traversal that can throw outside
        // the session and costs an extra round-trip.
        masterServiceRepository.findByIdAndMasterId(serviceId, masterId) ?: throw notFound()

    private fun ownedSupplier(id: UUID, masterId: UUID): Supplier =
        supplierRepository.findByIdAndMasterId(id, masterId) ?: throw NotFoundException("Поставщик не найден")

    private fun recordMovement(
        item: InventoryItem,
        type: StockMovementType,
        deltaMilliunits: Long,
        unitCostKopecks: Long?,
        referenceId: UUID?,
        // Pass the ownership-checked Supplier entity, never a raw id — so a movement can only ever
        // reference a supplier that was resolved via ownedSupplier (no cross-master id can slip in).
        supplier: Supplier?,
        note: String?,
    ) {
        movementRepository.save(
            StockMovement(
                master = item.master,
                item = item,
                type = type,
                quantityDeltaMilliunits = deltaMilliunits,
                balanceAfterMilliunits = item.stockMilliunits, // already updated by the caller
                unitCostKopecks = unitCostKopecks,
                referenceId = referenceId,
                supplierId = supplier?.id,
                note = note,
            ),
        )
    }

    /**
     * Weighted-average unit cost after receiving [addQty] units at [addCost]. Keeps inventory valuation
     * accurate (vs last-cost). All Long; divides last; falls back to [addCost] when there is no prior
     * stock (or both are zero) to avoid a divide-by-zero.
     */
    private fun weightedAverageCost(oldQty: Long, oldCost: Long, addQty: Long, addCost: Long): Long {
        val total = oldQty + addQty
        if (total <= 0L) return addCost
        return (oldQty * oldCost + addQty * addCost) / total
    }

    private fun notFound() = NotFoundException("Материал не найден")
}
