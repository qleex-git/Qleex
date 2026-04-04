package com.qleex.salons.dto

import com.qleex.masters.enums.DayOfWeek
import com.qleex.salons.entity.SalonMasterSchedule
import jakarta.validation.constraints.NotNull
import java.time.LocalTime

data class SalonMasterScheduleDto(
    @field:NotNull val dayOfWeek: DayOfWeek,
    @field:NotNull val startTime: LocalTime,
    @field:NotNull val endTime: LocalTime,
) {
    companion object {
        fun from(s: SalonMasterSchedule) = SalonMasterScheduleDto(
            dayOfWeek = s.dayOfWeek,
            startTime = s.startTime,
            endTime = s.endTime,
        )
    }
}
