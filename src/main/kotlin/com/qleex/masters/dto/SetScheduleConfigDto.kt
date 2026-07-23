package com.qleex.masters.dto

import com.qleex.masters.enums.ScheduleType
import jakarta.validation.constraints.Max
import jakarta.validation.constraints.Min
import jakarta.validation.constraints.NotNull
import java.time.LocalDate
import java.time.LocalTime

/**
 * Request body for the targeted «тип графика» update (PUT /app/masters/me/schedule-config,
 * Feature 4). Targeted, NOT the full-replace profile PUT — same reason as slot-step: the
 * full PUT once wiped address/geo/socials, so scheduling settings get their own endpoints.
 *
 * [scheduleType] is mandatory (declared nullable only so a missing value is a clean 400
 * VALIDATION_ERROR, not an opaque Jackson failure). The `cycle*` fields are required only
 * when [scheduleType] = CYCLIC — that cross-field rule + the ordering/range checks live in
 * MasterProfileService.updateScheduleConfig, backed by the DB `master_profiles_cyclic_shape_check`.
 */
data class SetScheduleConfigDto(
    @field:NotNull(message = "Тип графика обязателен")
    val scheduleType: ScheduleType?,
    @field:Min(1) @field:Max(31) val cycleWorkDays: Int? = null,
    @field:Min(0) @field:Max(31) val cycleOffDays: Int? = null,
    val cycleAnchorDate: LocalDate? = null,
    val cycleStartTime: LocalTime? = null,
    val cycleEndTime: LocalTime? = null,
    val scheduleEffectiveFrom: LocalDate? = null,
    val scheduleEffectiveTo: LocalDate? = null,
)
