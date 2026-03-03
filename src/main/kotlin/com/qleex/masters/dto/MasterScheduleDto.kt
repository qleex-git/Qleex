package com.qleex.masters.dto

import com.qleex.masters.entity.MasterSchedule
import com.qleex.masters.enums.DayOfWeek
import java.time.LocalTime
import java.util.UUID

data class MasterScheduleDto(
    val id: UUID,
    val dayOfWeek: DayOfWeek,
    val startTime: LocalTime,
    val endTime: LocalTime,
) {
    companion object {
        fun from(s: MasterSchedule) = MasterScheduleDto(
            id = s.id!!,
            dayOfWeek = s.dayOfWeek,
            startTime = s.startTime,
            endTime = s.endTime,
        )
    }
}
