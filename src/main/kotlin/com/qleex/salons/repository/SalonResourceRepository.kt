package com.qleex.salons.repository

import com.qleex.salons.entity.SalonResource
import org.springframework.data.jpa.repository.JpaRepository
import java.util.UUID

interface SalonResourceRepository : JpaRepository<SalonResource, UUID> {
    fun findAllBySalonIdAndIsActiveTrueOrderBySortOrder(salonId: UUID): List<SalonResource>
    fun findAllBySalonIdOrderBySortOrder(salonId: UUID): List<SalonResource>
    fun countBySalonIdAndIsActiveTrue(salonId: UUID): Int
}
