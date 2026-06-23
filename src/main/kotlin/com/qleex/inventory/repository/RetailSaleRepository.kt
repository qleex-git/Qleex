package com.qleex.inventory.repository

import com.qleex.inventory.entity.RetailSale
import org.springframework.data.domain.Pageable
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import java.util.UUID

interface RetailSaleRepository : JpaRepository<RetailSale, UUID> {

    /** Recent retail sales for a master (newest first), item eager-loaded to avoid N+1 on the name. */
    @Query(
        "SELECT s FROM RetailSale s JOIN FETCH s.item WHERE s.master.id = :masterId ORDER BY s.soldAt DESC",
    )
    fun findRecentByMaster(@Param("masterId") masterId: UUID, pageable: Pageable): List<RetailSale>
}
