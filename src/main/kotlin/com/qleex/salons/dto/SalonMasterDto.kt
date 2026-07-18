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
    // Trust signals for public salon team cards. Salon masters carry no
    // denormalised rating (unlike platform MasterProfile), so these are
    // aggregated live: `rating` is the AVG of APPROVED reviews across this
    // salon master's bookings (null when none), `reviewCount` the matching
    // approved-review count. Populated in a single batch query by
    // SalonMasterService.listMasters — see ReviewRepository.ratingsBySalonMasterIdIn
    // (one GROUP BY for the whole list, no per-master N+1).
    val rating: Double?,
    val reviewCount: Long,
    val createdAt: Instant,
) {
    companion object {
        fun from(
            master: SalonMaster,
            schedules: List<SalonMasterSchedule>,
            services: List<SalonMasterService>,
            today: LocalDate = LocalDate.now(),
            rating: Double? = null,
            reviewCount: Long = 0,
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
            rating = rating,
            reviewCount = reviewCount,
            createdAt = master.createdAt,
        )
    }
}
