package com.qleex.inventory.repository

import com.qleex.inventory.entity.InventoryItem
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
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
}
