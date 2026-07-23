package com.qleex.masters

import com.qleex.bookings.cyclicScheduleOrNull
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
 * Priority: Vacation > Exception > Cyclic rotation > Weekly schedule.
 *
 * NOTE (Feature 4 parity): this helper backs the WRITE guard
 * ([com.qleex.bookings.SlotAvailabilityService.validateWithinSchedule]) and the public
 * `/availability` day-grid ([MasterAvailabilityQueryService]) — surfaces that do NOT build a
 * [com.qleex.bookings.SlotEngine.SlotSearchContext]. The cyclic branch here MUST stay in lockstep
 * with [com.qleex.bookings.SlotEngine.resolveDayForContext]; both reuse the same
 * [com.qleex.bookings.SlotEngine.CyclicSchedule.isWorkingDay]/`isWithinValidity` math so there is
 * one source of rotation truth. Omitting it here is what made read (cyclic-aware) diverge from
 * write (weekly-only) for a cyclic master.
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

    // 3. Cyclic/shift rotation (Feature 4) — when configured it REPLACES the weekly grid,
    // exactly as SlotEngine.resolveDayForContext does for the read path. Same CyclicSchedule
    // math → read and write cannot diverge for a cyclic master.
    val cyclic = master.cyclicScheduleOrNull()
    if (cyclic != null) {
        return if (cyclic.isWithinValidity(date) && cyclic.isWorkingDay(date)) {
            DayAvailability(available = true, windows = listOf(TimeWindow(cyclic.start, cyclic.end)))
        } else {
            DayAvailability(available = false, closedReason = ClosedReason.NO_SCHEDULE)
        }
    }

    // 4. Fall back to weekly schedule
    if (weeklySchedules.isEmpty()) {
        return DayAvailability(available = false, closedReason = ClosedReason.NO_SCHEDULE)
    }

    return DayAvailability(
        available = true,
        windows = weeklySchedules.map { TimeWindow(it.startTime, it.endTime) },
    )
}
