package com.qleex.salons.repository

import com.qleex.salons.entity.SalonMasterSchedule
import org.springframework.data.jpa.repository.JpaRepository
import java.util.UUID

interface SalonMasterScheduleRepository : JpaRepository<SalonMasterSchedule, UUID> {
    fun findAllBySalonMasterId(salonMasterId: UUID): List<SalonMasterSchedule>
    fun findAllBySalonMasterIdIn(salonMasterIds: Collection<UUID>): List<SalonMasterSchedule>
    fun deleteAllBySalonMasterId(salonMasterId: UUID)
}
