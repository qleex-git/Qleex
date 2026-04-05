package com.qleex.salons.repository

import com.qleex.salons.entity.SalonMasterScheduleException
import org.springframework.data.jpa.repository.JpaRepository
import java.time.LocalDate
import java.util.UUID

interface SalonMasterScheduleExceptionRepository : JpaRepository<SalonMasterScheduleException, UUID> {
    fun findAllBySalonMasterId(salonMasterId: UUID): List<SalonMasterScheduleException>
    fun findBySalonMasterIdAndExceptionDate(salonMasterId: UUID, exceptionDate: LocalDate): SalonMasterScheduleException?
    fun findAllBySalonMasterIdAndExceptionDateBetween(
        salonMasterId: UUID,
        from: LocalDate,
        to: LocalDate,
    ): List<SalonMasterScheduleException>
    fun countBySalonMasterId(salonMasterId: UUID): Long
    fun deleteBySalonMasterIdAndId(salonMasterId: UUID, id: UUID): Long
}
