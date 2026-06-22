package com.qleex.inventory.repository

import com.qleex.inventory.entity.InventoryItem
import org.springframework.data.jpa.repository.JpaRepository
import java.util.UUID

interface InventoryItemRepository : JpaRepository<InventoryItem, UUID> {

    fun findAllByMasterIdAndIsActiveTrueOrderByNameAsc(masterId: UUID): List<InventoryItem>

    /** Ownership-scoped lookup — never load another master's item by raw id. */
    fun findByIdAndMasterId(id: UUID, masterId: UUID): InventoryItem?
}
