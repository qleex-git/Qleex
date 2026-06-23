package com.qleex.inventory.repository

import com.qleex.inventory.entity.Supplier
import org.springframework.data.jpa.repository.JpaRepository
import java.util.UUID

interface SupplierRepository : JpaRepository<Supplier, UUID> {

    fun findAllByMasterIdAndIsActiveTrueOrderByNameAsc(masterId: UUID): List<Supplier>

    /** Ownership-scoped lookup — never load another master's supplier by raw id. */
    fun findByIdAndMasterId(id: UUID, masterId: UUID): Supplier?
}
