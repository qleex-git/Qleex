package com.qleex.salons.dto

import com.qleex.salons.entity.SalonMaster
import com.qleex.salons.entity.SalonMasterSchedule
import com.qleex.salons.entity.SalonMasterService
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

data class SalonMasterDto(
    val id: UUID,
    val displayName: String,
    val avatarUrl: String?,
    val bio: String?,
    val sortOrder: Int,
    val bufferMinutes: Int,
    val vacationStart: LocalDate?,
    val vacationEnd: LocalDate?,
    val onVacation: Boolean,
    val schedule: List<SalonMasterScheduleDto>,
    val services: List<SalonMasterServiceDto>,
    val createdAt: Instant,
) {
    companion object {
        fun from(
            master: SalonMaster,
            schedules: List<SalonMasterSchedule>,
            services: List<SalonMasterService>,
            today: LocalDate = LocalDate.now(),
        ) = SalonMasterDto(
            id = master.id!!,
            displayName = master.displayName,
            avatarUrl = master.avatarUrl,
            bio = master.bio,
            sortOrder = master.sortOrder,
            bufferMinutes = master.bufferMinutes,
            vacationStart = master.vacationStart,
            vacationEnd = master.vacationEnd,
            onVacation = master.vacationStart != null && master.vacationEnd != null &&
                !today.isBefore(master.vacationStart) && !today.isAfter(master.vacationEnd),
            schedule = schedules.map { SalonMasterScheduleDto.from(it) },
            services = services.map { SalonMasterServiceDto.from(it) },
            createdAt = master.createdAt,
        )
    }
}
