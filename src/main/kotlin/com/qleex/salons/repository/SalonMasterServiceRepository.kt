package com.qleex.salons.repository

import com.qleex.salons.entity.SalonMasterService
import org.springframework.data.jpa.repository.JpaRepository
import java.util.UUID

interface SalonMasterServiceRepository : JpaRepository<SalonMasterService, UUID> {
    fun findAllBySalonMasterIdAndIsActiveTrue(salonMasterId: UUID): List<SalonMasterService>
    fun findAllBySalonMasterIdInAndIsActiveTrue(salonMasterIds: Collection<UUID>): List<SalonMasterService>
    fun deleteAllBySalonMasterId(salonMasterId: UUID)
    fun findAllBySalonServiceId(salonServiceId: UUID): List<SalonMasterService>
    fun existsBySalonServiceIdAndIsActiveTrue(salonServiceId: UUID): Boolean
    fun findBySalonMasterIdAndSalonServiceId(salonMasterId: UUID, salonServiceId: UUID): SalonMasterService?
}
