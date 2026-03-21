package com.qleex.masters.repository

import com.qleex.masters.entity.MasterSchedule
import com.qleex.masters.enums.DayOfWeek
import org.springframework.data.jpa.repository.JpaRepository
import java.util.UUID

interface MasterScheduleRepository : JpaRepository<MasterSchedule, UUID> {
    fun findAllByMasterId(masterId: UUID): List<MasterSchedule>
    fun deleteAllByMasterId(masterId: UUID)
    fun findAllByMasterIdAndDayOfWeek(masterId: UUID, dayOfWeek: DayOfWeek): List<MasterSchedule>
    fun existsByMasterId(masterId: UUID): Boolean
    fun findAllByMasterIdIn(masterIds: Collection<UUID>): List<MasterSchedule>
}
