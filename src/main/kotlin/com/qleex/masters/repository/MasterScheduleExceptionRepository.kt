package com.qleex.masters.repository

import com.qleex.masters.entity.MasterScheduleException
import org.springframework.data.jpa.repository.JpaRepository
import java.time.LocalDate
import java.util.UUID

interface MasterScheduleExceptionRepository : JpaRepository<MasterScheduleException, UUID> {
    fun findAllByMasterId(masterId: UUID): List<MasterScheduleException>
    fun findByMasterIdAndExceptionDate(masterId: UUID, exceptionDate: LocalDate): MasterScheduleException?
    fun findAllByMasterIdAndExceptionDateBetween(
        masterId: UUID,
        from: LocalDate,
        to: LocalDate,
    ): List<MasterScheduleException>
    fun countByMasterId(masterId: UUID): Long
    fun deleteByMasterIdAndId(masterId: UUID, id: UUID): Long
    fun findAllByMasterIdInAndExceptionDateBetween(
        masterIds: Collection<UUID>,
        from: LocalDate,
        to: LocalDate,
    ): List<MasterScheduleException>
}
