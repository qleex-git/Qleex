package com.qleex.inventory.repository

import com.qleex.inventory.entity.InventoryItem
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import java.time.Instant
import java.util.UUID

interface InventoryItemRepository : JpaRepository<InventoryItem, UUID> {

    fun findAllByMasterIdAndIsActiveTrueOrderByNameAsc(masterId: UUID): List<InventoryItem>

    /** Ownership-scoped lookup — never load another master's item by raw id. */
    fun findByIdAndMasterId(id: UUID, masterId: UUID): InventoryItem?

    /** Active items at or below their low-stock threshold (threshold must be set). */
    @Query(
        "SELECT i FROM InventoryItem i WHERE i.master.id = :masterId AND i.isActive = true " +
            "AND i.lowStockThresholdMilliunits IS NOT NULL " +
            "AND i.stockMilliunits <= i.lowStockThresholdMilliunits ORDER BY i.name ASC",
    )
    fun findLowStock(@Param("masterId") masterId: UUID): List<InventoryItem>

    /** Active items needing attention: low-stock OR at/below reorder point OR expiring by [expiryCutoff]. */
    @Query(
        "SELECT i FROM InventoryItem i WHERE i.master.id = :masterId AND i.isActive = true AND (" +
            "(i.lowStockThresholdMilliunits IS NOT NULL AND i.stockMilliunits <= i.lowStockThresholdMilliunits) OR " +
            "(i.reorderPointMilliunits IS NOT NULL AND i.stockMilliunits <= i.reorderPointMilliunits) OR " +
            "(i.expiresAt IS NOT NULL AND i.expiresAt <= :expiryCutoff)) ORDER BY i.name ASC",
    )
    fun findNeedingAttention(
        @Param("masterId") masterId: UUID,
        @Param("expiryCutoff") expiryCutoff: Instant,
    ): List<InventoryItem>
}
