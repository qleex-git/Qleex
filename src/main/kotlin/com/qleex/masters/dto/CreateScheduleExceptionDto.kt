package com.qleex.masters.dto

import com.qleex.masters.enums.ScheduleExceptionType
import jakarta.validation.constraints.Size
import java.time.LocalDate
import java.time.LocalTime

data class CreateScheduleExceptionDto(
    val date: LocalDate,
    val type: ScheduleExceptionType,
    val startTime: LocalTime? = null,
    val endTime: LocalTime? = null,
    @field:Size(max = 200) val note: String? = null,
)
