package com.qleex.salons.repository

import com.qleex.salons.entity.SalonMaster
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Query
import java.util.UUID

interface SalonMasterRepository : JpaRepository<SalonMaster, UUID> {
    fun findAllBySalonIdAndIsActiveTrueOrderBySortOrder(salonId: UUID): List<SalonMaster>
    fun findAllBySalonId(salonId: UUID): List<SalonMaster>
    fun countBySalonId(salonId: UUID): Int

    @Query("SELECT sm.salon.id, COUNT(sm) FROM SalonMaster sm WHERE sm.salon.id IN :salonIds GROUP BY sm.salon.id")
    fun countsBySalonIds(salonIds: Collection<UUID>): List<Array<Any>>
}
