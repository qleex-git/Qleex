package com.qleex.masters.dto

import com.qleex.masters.entity.MasterScheduleException
import com.qleex.masters.enums.ScheduleExceptionType
import com.qleex.salons.entity.SalonMasterScheduleException
import java.time.LocalDate
import java.time.LocalTime
import java.util.UUID

data class ScheduleExceptionDto(
    val id: UUID,
    val date: LocalDate,
    val type: ScheduleExceptionType,
    val startTime: LocalTime?,
    val endTime: LocalTime?,
    val note: String?,
) {
    companion object {
        fun from(e: MasterScheduleException) = ScheduleExceptionDto(
            id = e.id!!,
            date = e.exceptionDate,
            type = e.type,
            startTime = e.startTime,
            endTime = e.endTime,
            note = e.note,
        )

        fun from(e: SalonMasterScheduleException) = ScheduleExceptionDto(
            id = e.id!!,
            date = e.exceptionDate,
            type = e.type,
            startTime = e.startTime,
            endTime = e.endTime,
            note = e.note,
        )
    }
}
