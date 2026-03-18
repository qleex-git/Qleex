package com.qleex.masters

import com.qleex.masters.entity.MasterProfile
import com.qleex.masters.entity.MasterSchedule
import com.qleex.masters.entity.MasterScheduleException
import com.qleex.masters.enums.ClosedReason
import com.qleex.masters.enums.ScheduleExceptionType
import java.time.LocalDate
import java.time.LocalTime

/**
 * Single source of truth for determining a master's availability on a given date.
 *
 * Priority: Vacation > Exception > Weekly schedule
 */
data class DayAvailability(
    val available: Boolean,
    val closedReason: ClosedReason? = null,
    val windows: List<TimeWindow> = emptyList(),
)

data class TimeWindow(val start: LocalTime, val end: LocalTime)

fun resolveDayAvailability(
    master: MasterProfile,
    date: LocalDate,
    weeklySchedules: List<MasterSchedule>,
    exception: MasterScheduleException?,
): DayAvailability {
    // 1. Vacation takes highest priority
    if (master.vacationStart != null && master.vacationEnd != null &&
        !date.isBefore(master.vacationStart) && !date.isAfter(master.vacationEnd)
    ) {
        return DayAvailability(available = false, closedReason = ClosedReason.VACATION)
    }

    // 2. Exception overrides weekly schedule
    if (exception != null) {
        return when (exception.type) {
            ScheduleExceptionType.DAY_OFF ->
                DayAvailability(available = false, closedReason = ClosedReason.DAY_OFF)
            ScheduleExceptionType.CUSTOM_HOURS ->
                DayAvailability(
                    available = true,
                    windows = listOf(TimeWindow(exception.startTime!!, exception.endTime!!)),
                )
        }
    }

    // 3. Fall back to weekly schedule
    if (weeklySchedules.isEmpty()) {
        return DayAvailability(available = false, closedReason = ClosedReason.NO_SCHEDULE)
    }

    return DayAvailability(
        available = true,
        windows = weeklySchedules.map { TimeWindow(it.startTime, it.endTime) },
    )
}
