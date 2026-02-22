package com.qlee.masters.repository

import com.qlee.masters.entity.MasterSchedule
import com.qlee.masters.enums.DayOfWeek
import org.springframework.data.jpa.repository.JpaRepository
import java.util.UUID

interface MasterScheduleRepository : JpaRepository<MasterSchedule, UUID> {
    fun findAllByMasterId(masterId: UUID): List<MasterSchedule>
    fun deleteAllByMasterId(masterId: UUID)
    fun findAllByMasterIdAndDayOfWeek(masterId: UUID, dayOfWeek: DayOfWeek): List<MasterSchedule>
}
