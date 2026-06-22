package com.qleex.inventory.repository

import com.qleex.inventory.entity.ServiceMaterial
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Query
import java.util.UUID

interface ServiceMaterialRepository : JpaRepository<ServiceMaterial, UUID> {

    /** BOM for a service, with the item fetch-joined for DTO mapping outside a transaction. */
    @Query("SELECT sm FROM ServiceMaterial sm JOIN FETCH sm.inventoryItem WHERE sm.service.id = :serviceId")
    fun findAllByServiceIdWithItem(serviceId: UUID): List<ServiceMaterial>

    fun deleteAllByServiceId(serviceId: UUID)
}
