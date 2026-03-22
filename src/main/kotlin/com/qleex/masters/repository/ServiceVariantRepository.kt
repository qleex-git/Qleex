package com.qleex.masters.repository

import com.qleex.masters.entity.ServiceVariant
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import java.util.UUID

interface ServiceVariantRepository : JpaRepository<ServiceVariant, UUID> {
    fun findByServiceIdAndIsActiveTrueOrderBySortOrder(serviceId: UUID): List<ServiceVariant>
    fun findByIdAndServiceId(id: UUID, serviceId: UUID): ServiceVariant?
    fun countByServiceIdAndIsActiveTrue(serviceId: UUID): Long
    fun findAllByServiceIdInAndIsActiveTrue(serviceIds: List<UUID>): List<ServiceVariant>

    @Modifying
    @Query("UPDATE ServiceVariant v SET v.isActive = false WHERE v.service.id = :serviceId")
    fun deactivateAllByServiceId(@Param("serviceId") serviceId: UUID): Int
}
