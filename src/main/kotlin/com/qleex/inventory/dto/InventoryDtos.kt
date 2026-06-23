package com.qleex.inventory.dto

import com.qleex.inventory.entity.InventoryItem
import com.qleex.inventory.entity.RetailSale
import com.qleex.inventory.entity.ServiceMaterial
import com.qleex.inventory.entity.StockMovement
import com.qleex.inventory.entity.Supplier
import com.qleex.inventory.enums.StockMovementType
import jakarta.validation.Valid
import jakarta.validation.constraints.Max
import jakarta.validation.constraints.Min
import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.NotNull
import jakarta.validation.constraints.Size
import java.util.UUID

/**
 * #11 inventory wire-format. Money in **kopecks** (Long; ₽ = kopecks/100 — material cost can be
 * sub-ruble, so kopecks not whole-ruble Int), quantity in **milliunits** (Long; unit = milliunits/1000).
 * The FE formats both; the contract stays integer-precise (no float).
 */
data class InventoryItemDto(
    val id: UUID,
    val name: String,
    val unit: String,
    val unitCostKopecks: Long,
    val stockMilliunits: Long,
    val lowStockThresholdMilliunits: Long?,
    val lowStock: Boolean,
    val reorderPointMilliunits: Long?,
    val needsReorder: Boolean,
    val expiresAt: java.time.Instant?,
    val isActive: Boolean,
) {
    companion object {
        fun from(item: InventoryItem): InventoryItemDto {
            val threshold = item.lowStockThresholdMilliunits
            val reorderPoint = item.reorderPointMilliunits
            return InventoryItemDto(
                id = item.id!!,
                name = item.name,
                unit = item.unit,
                unitCostKopecks = item.unitCostKopecks,
                stockMilliunits = item.stockMilliunits,
                lowStockThresholdMilliunits = threshold,
                lowStock = threshold != null && item.stockMilliunits <= threshold,
                reorderPointMilliunits = reorderPoint,
                needsReorder = reorderPoint != null && item.stockMilliunits <= reorderPoint,
                expiresAt = item.expiresAt,
                isActive = item.isActive,
            )
        }
    }
}

data class UpsertInventoryItemDto(
    @field:NotBlank @field:Size(max = 100) val name: String,
    @field:NotBlank @field:Size(max = 20) val unit: String,
    // Upper bounds keep COGS arithmetic (unitCost × qty × count / 1000) far from Long overflow while
    // staying far above any plausible real value: ≤ 1,000,000 ₽ per unit, ≤ 100,000 units of stock.
    @field:Min(0) @field:Max(MAX_COST_KOPECKS) val unitCostKopecks: Long,
    @field:Min(0) @field:Max(MAX_QTY_MILLIUNITS) val stockMilliunits: Long,
    @field:Min(0) @field:Max(MAX_QTY_MILLIUNITS) val lowStockThresholdMilliunits: Long? = null,
    @field:Min(0) @field:Max(MAX_QTY_MILLIUNITS) val reorderPointMilliunits: Long? = null,
    val expiresAt: java.time.Instant? = null,
)

data class ServiceMaterialDto(
    val inventoryItemId: UUID,
    val name: String,
    val unit: String,
    val quantityMilliunits: Long,
) {
    companion object {
        fun from(sm: ServiceMaterial): ServiceMaterialDto = ServiceMaterialDto(
            inventoryItemId = sm.inventoryItem.id!!,
            name = sm.inventoryItem.name,
            unit = sm.inventoryItem.unit,
            quantityMilliunits = sm.quantityMilliunits,
        )
    }
}

/** Replace the whole BOM for a service with these lines (empty list clears it). */
data class SetServiceMaterialsDto(
    @field:Valid val materials: List<ServiceMaterialLine> = emptyList(),
)

data class ServiceMaterialLine(
    @field:NotNull val inventoryItemId: UUID,
    @field:Min(1) @field:Max(MAX_QTY_MILLIUNITS) val quantityMilliunits: Long,
)

/** Anti-overflow caps for inventory money/quantity (far above any real value). */
const val MAX_COST_KOPECKS: Long = 100_000_000L // 1,000,000 ₽ per unit
const val MAX_QTY_MILLIUNITS: Long = 100_000_000L // 100,000 units

/** Приёмка/закуп — add stock; an optional unitCost blends into the item's weighted-average cost. */
data class ReceiveStockDto(
    @field:Min(1) @field:Max(MAX_QTY_MILLIUNITS) val quantityMilliunits: Long,
    @field:Min(0) @field:Max(MAX_COST_KOPECKS) val unitCostKopecks: Long? = null,
    val supplierId: UUID? = null,
    @field:Size(max = 200) val note: String? = null,
)

data class UpsertSupplierDto(
    @field:NotBlank @field:Size(max = 120) val name: String,
    @field:Size(max = 200) val contact: String? = null,
    @field:Size(max = 500) val note: String? = null,
)

data class SupplierDto(
    val id: UUID,
    val name: String,
    val contact: String?,
    val note: String?,
) {
    companion object {
        // The list endpoint is inherently active-only and delete is a soft-delete with no re-activate,
        // so isActive would always be true in responses — omitted from the contract.
        fun from(s: Supplier): SupplierDto = SupplierDto(s.id!!, s.name, s.contact, s.note)
    }
}

/** Retail product sale — sell [quantityMilliunits] of an item at [unitPriceKopecks] (− stock, + income). */
data class SellRetailDto(
    @field:Min(1) @field:Max(MAX_QTY_MILLIUNITS) val quantityMilliunits: Long,
    @field:Min(0) @field:Max(MAX_COST_KOPECKS) val unitPriceKopecks: Long,
    val clientId: UUID? = null,
)

data class RetailSaleDto(
    val id: UUID,
    val itemId: UUID,
    val itemName: String,
    val quantityMilliunits: Long,
    val unitPriceKopecks: Long,
    val totalKopecks: Long,
    val clientId: UUID?,
    val soldAt: java.time.Instant,
) {
    companion object {
        fun from(s: RetailSale): RetailSaleDto = RetailSaleDto(
            id = s.id!!,
            itemId = s.item.id!!,
            itemName = s.item.name,
            quantityMilliunits = s.quantityMilliunits,
            unitPriceKopecks = s.unitPriceKopecks,
            totalKopecks = s.totalKopecks,
            clientId = s.clientId,
            soldAt = s.soldAt,
        )
    }
}

/** Корректировка/инвентаризация — set on-hand stock to an absolute value (records the signed delta). */
data class AdjustStockDto(
    @field:Min(0) @field:Max(MAX_QTY_MILLIUNITS) val newStockMilliunits: Long,
    @field:Size(max = 200) val note: String? = null,
)

data class StockMovementDto(
    val id: UUID,
    val itemId: UUID,
    val itemName: String,
    val type: StockMovementType,
    val quantityDeltaMilliunits: Long,
    val balanceAfterMilliunits: Long,
    val unitCostKopecks: Long?,
    val supplierId: UUID?,
    val note: String?,
    val createdAt: java.time.Instant,
) {
    companion object {
        fun from(m: StockMovement): StockMovementDto = StockMovementDto(
            id = m.id!!,
            itemId = m.item.id!!,
            itemName = m.item.name,
            type = m.type,
            quantityDeltaMilliunits = m.quantityDeltaMilliunits,
            balanceAfterMilliunits = m.balanceAfterMilliunits,
            unitCostKopecks = m.unitCostKopecks,
            supplierId = m.supplierId,
            note = m.note,
            createdAt = m.createdAt,
        )
    }
}
