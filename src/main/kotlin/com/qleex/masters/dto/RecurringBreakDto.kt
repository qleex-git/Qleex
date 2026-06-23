package com.qleex.masters.dto

import com.qleex.masters.entity.MasterRecurringBreak
import com.qleex.masters.enums.DayOfWeek
import jakarta.validation.constraints.NotEmpty
import jakarta.validation.constraints.Size
import java.time.LocalTime
import java.util.UUID

/** One recurring weekly break row (a single weekday + time window). */
data class RecurringBreakDto(
    val id: UUID,
    val dayOfWeek: DayOfWeek,
    val startTime: LocalTime,
    val endTime: LocalTime,
    val note: String?,
) {
    companion object {
        fun from(entity: MasterRecurringBreak) = RecurringBreakDto(
            id = entity.id!!,
            dayOfWeek = entity.dayOfWeek,
            startTime = entity.startTime,
            endTime = entity.endTime,
            note = entity.note,
        )
    }
}

/**
 * Create a recurring break across one or more weekdays in a single request — "lunch Mon–Fri" sends
 * five days + one window and the service writes one row per day. endTime > startTime is enforced in
 * the service (clearer Russian message than a bean-validation cross-field rule).
 */
data class CreateRecurringBreakDto(
    @field:NotEmpty(message = "Выберите хотя бы один день")
    val daysOfWeek: Set<DayOfWeek>,
    val startTime: LocalTime,
    val endTime: LocalTime,
    @field:Size(max = 100, message = "Заметка не длиннее 100 символов")
    val note: String? = null,
)
