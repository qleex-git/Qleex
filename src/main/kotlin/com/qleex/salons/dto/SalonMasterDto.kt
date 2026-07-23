package com.qleex.salons.dto

import com.qleex.bookings.enums.SlotType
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
    /**
     * «Шаг записи» in minutes (5/10/15/20/30/60; 15 = default) and «тип слотов»
     * (FIXED / PACKED) for this salon master's own calendar.
     *
     * NOT masked on the public view, unlike [com.qleex.masters.dto.MasterProfileDto.slotStepMinutes]:
     * this DTO has no public/private split at all — `listPublicMasters` returns the
     * very same instances as the owner-facing list, and the neighbouring scheduling
     * setting [bufferMinutes] has always been public here. Introducing a mask for
     * one field alone would leave the genuinely sensitive neighbour exposed while
     * pretending the surface is guarded. Neither value reveals capacity (that is
     * `maxBookingsPerDay`, which salon masters do not have) — only the cadence
     * behind an already-public slot list.
     */
    val slotStepMinutes: Int,
    val slotType: SlotType,
    /**
     * «Тип графика» (Feature 4, V91) — WEEKLY (недельная сетка) или CYCLIC (ротация
     * `2/2`, `сутки-трое` и т.п.). При CYCLIC заполнены `cycle*` и опциональный период
     * действия; при WEEKLY все они null. Зеркалит [com.qleex.masters.dto.MasterProfileDto].
     */
    val scheduleType: com.qleex.masters.enums.ScheduleType = com.qleex.masters.enums.ScheduleType.WEEKLY,
    val cycleWorkDays: Int? = null,
    val cycleOffDays: Int? = null,
    val cycleAnchorDate: LocalDate? = null,
    val cycleStartTime: java.time.LocalTime? = null,
    val cycleEndTime: java.time.LocalTime? = null,
    val scheduleEffectiveFrom: LocalDate? = null,
    val scheduleEffectiveTo: LocalDate? = null,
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
            slotStepMinutes = master.slotStepMinutes,
            slotType = master.slotType,
            scheduleType = master.scheduleType,
            cycleWorkDays = master.cycleWorkDays,
            cycleOffDays = master.cycleOffDays,
            cycleAnchorDate = master.cycleAnchorDate,
            cycleStartTime = master.cycleStartTime,
            cycleEndTime = master.cycleEndTime,
            scheduleEffectiveFrom = master.scheduleEffectiveFrom,
            scheduleEffectiveTo = master.scheduleEffectiveTo,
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
