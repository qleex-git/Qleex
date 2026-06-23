package com.qleex.inventory.repository

import com.qleex.inventory.entity.StockMovement
import org.springframework.data.domain.Pageable
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import java.util.UUID

interface StockMovementRepository : JpaRepository<StockMovement, UUID> {

    /** Recent movements for a master (newest first), item eager-loaded to avoid N+1 on the name. */
    @Query(
        "SELECT m FROM StockMovement m JOIN FETCH m.item " +
            "WHERE m.master.id = :masterId ORDER BY m.createdAt DESC",
    )
    fun findRecentByMaster(@Param("masterId") masterId: UUID, pageable: Pageable): List<StockMovement>

    /** Recent movements for one item of a master (newest first). */
    @Query(
        "SELECT m FROM StockMovement m JOIN FETCH m.item " +
            "WHERE m.master.id = :masterId AND m.item.id = :itemId ORDER BY m.createdAt DESC",
    )
    fun findRecentByMasterAndItem(
        @Param("masterId") masterId: UUID,
        @Param("itemId") itemId: UUID,
        pageable: Pageable,
    ): List<StockMovement>

    /** Purchase history for one supplier — RECEIPT movements that reference it, newest first. */
    @Query(
        "SELECT m FROM StockMovement m JOIN FETCH m.item " +
            "WHERE m.master.id = :masterId AND m.supplierId = :supplierId " +
            "AND m.type = com.qleex.inventory.enums.StockMovementType.RECEIPT ORDER BY m.createdAt DESC",
    )
    fun findRecentByMasterAndSupplier(
        @Param("masterId") masterId: UUID,
        @Param("supplierId") supplierId: UUID,
        pageable: Pageable,
    ): List<StockMovement>
}
