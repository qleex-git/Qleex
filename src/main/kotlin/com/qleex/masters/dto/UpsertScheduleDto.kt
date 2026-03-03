package com.qleex.masters.dto

import com.qleex.masters.enums.DayOfWeek
import jakarta.validation.constraints.NotEmpty
import jakarta.validation.constraints.NotNull
import java.time.LocalTime

data class UpsertScheduleDto(
    @field:NotEmpty val slots: List<ScheduleSlotDto>,
)

data class ScheduleSlotDto(
    @field:NotNull val dayOfWeek: DayOfWeek,
    @field:NotNull val startTime: LocalTime,
    @field:NotNull val endTime: LocalTime,
)
