package com.qleex.salons.repository

import com.qleex.salons.entity.SalonService
import org.springframework.data.jpa.repository.JpaRepository
import java.util.UUID

interface SalonServiceRepository : JpaRepository<SalonService, UUID> {
    fun findAllBySalonIdAndIsActiveTrueOrderBySortOrder(salonId: UUID): List<SalonService>
    fun findAllBySalonIdOrderBySortOrder(salonId: UUID): List<SalonService>
    fun countBySalonIdAndIsActiveTrue(salonId: UUID): Int
}
