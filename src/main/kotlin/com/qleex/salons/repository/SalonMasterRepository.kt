package com.qleex.salons.repository

import com.qleex.salons.entity.SalonMaster
import org.springframework.data.jpa.repository.JpaRepository
import java.util.UUID

interface SalonMasterRepository : JpaRepository<SalonMaster, UUID> {
    fun findAllBySalonIdAndIsActiveTrueOrderBySortOrder(salonId: UUID): List<SalonMaster>
    fun findAllBySalonId(salonId: UUID): List<SalonMaster>
    fun countBySalonId(salonId: UUID): Int
}
