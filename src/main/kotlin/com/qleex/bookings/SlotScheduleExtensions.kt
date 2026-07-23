package com.qleex.bookings

import com.qleex.masters.entity.MasterProfile
import com.qleex.masters.enums.ScheduleType

/**
 * The master's [SlotEngine.CyclicSchedule] when they are on a CYCLIC rotation, else null
 * (→ the engine keeps the weekly grid). Every [SlotEngine.SlotSearchContext] builder that
 * has the full [MasterProfile] MUST set `cyclicSchedule = master.cyclicScheduleOrNull()`,
 * or a cyclic master diverges between surfaces. Null-safe: any missing rotation field
 * (should be impossible given the DB CHECK) degrades to the weekly grid rather than throwing.
 */
fun MasterProfile.cyclicScheduleOrNull(): SlotEngine.CyclicSchedule? {
    if (scheduleType != ScheduleType.CYCLIC) return null
    return SlotEngine.CyclicSchedule(
        workDays = cycleWorkDays ?: return null,
        offDays = cycleOffDays ?: return null,
        anchor = cycleAnchorDate ?: return null,
        start = cycleStartTime ?: return null,
        end = cycleEndTime ?: return null,
        effectiveFrom = scheduleEffectiveFrom,
        effectiveTo = scheduleEffectiveTo,
    )
}
