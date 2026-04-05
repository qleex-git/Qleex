package com.qleex.masters

import com.qleex.masters.enums.ScheduleExceptionType
import java.time.LocalTime

/**
 * Structural contract for schedule exceptions consumed by [com.qleex.bookings.SlotEngine].
 * Implemented by both [com.qleex.masters.entity.MasterScheduleException] (individual masters)
 * and [com.qleex.salons.entity.SalonMasterScheduleException] (salon masters).
 */
interface ScheduleExceptionData {
    val type: ScheduleExceptionType
    val startTime: LocalTime?
    val endTime: LocalTime?
}
