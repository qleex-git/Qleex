package com.qleex.bookings.recurring

import com.qleex.common.time.safeZoneId
import com.qleex.masters.enums.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZonedDateTime

object RecurrencePolicy {
    const val MAX_ACTIVE_SERIES = 5
    const val GENERATION_HORIZON_DAYS = 7L
    const val MAX_CONSECUTIVE_SKIPS = 4
    const val MAX_CATCHUP_ITERATIONS = 10

    fun advanceDate(current: LocalDate, intervalWeeks: Int): LocalDate =
        current.plusWeeks(intervalWeeks.toLong())

    fun toInstant(date: LocalDate, time: LocalTime, timezone: String): Instant =
        ZonedDateTime.of(date, time, safeZoneId(timezone)).toInstant()

    fun extractLocalParts(instant: Instant, timezone: String): Pair<DayOfWeek, LocalTime> {
        val zdt = instant.atZone(safeZoneId(timezone))
        val dow = DayOfWeek.valueOf(zdt.dayOfWeek.name)
        return dow to zdt.toLocalTime()
    }

    fun isExpired(nextDate: LocalDate, endsOn: LocalDate?): Boolean =
        endsOn != null && nextDate.isAfter(endsOn)

    fun isUngeneratable(consecutiveSkips: Int): Boolean =
        consecutiveSkips >= MAX_CONSECUTIVE_SKIPS
}
