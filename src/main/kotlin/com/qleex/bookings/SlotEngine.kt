package com.qleex.bookings

import com.qleex.bookings.dto.SlotDto
import com.qleex.masters.DayAvailability
import com.qleex.masters.ScheduleExceptionData
import com.qleex.masters.TimeWindow
import com.qleex.masters.enums.DayOfWeek
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Component
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.ChronoUnit

@Component
class SlotEngine(private val clock: Clock) {
    private val log = LoggerFactory.getLogger(javaClass)

    companion object {
        const val SLOT_STEP_MINUTES = 15L
        const val MIN_LEAD_TIME_MINUTES = 30L
    }

    data class SlotSearchContext(
        val zone: ZoneId,
        val now: Instant,
        val durationSeconds: Long,
        val bufferSeconds: Long,
        val vacationStart: LocalDate?,
        val vacationEnd: LocalDate?,
        val schedulesByDow: Map<DayOfWeek, List<TimeWindow>>,
        val exceptionsByDate: Map<LocalDate, ScheduleExceptionData>,
        val bookings: List<BookingSlice>,
        val timeBlocks: List<TimeBlockSlice> = emptyList(),
        // Minimum lead time before a slot may be booked. Defaults to the engine
        // floor; public slot listings pass the master's minAdvanceMinutes so the
        // listed slots match what createBooking will actually accept (otherwise a
        // 30-min-out slot is shown but rejected at booking time for the default
        // 120-min master). The effective cutoff is max(floor, this).
        val minLeadTimeMinutes: Long = MIN_LEAD_TIME_MINUTES,
        // feature #13 — anti-burnout daily cap (null = unlimited). When the day already holds
        // this many bookings, the day is full → no slots are offered (mirrors the create-side
        // reject). Each SlotSearchContext builder must set this from master.maxBookingsPerDay.
        val maxBookingsPerDay: Int? = null,
    )

    data class BookingSlice(val startsAt: Instant, val endsAt: Instant)

    data class TimeBlockSlice(val startsAt: Instant, val endsAt: Instant)

    fun findSlotsForDay(ctx: SlotSearchContext, date: LocalDate): List<SlotDto> {
        val availability = resolveDayForContext(ctx, date)
        if (!availability.available) return emptyList()

        val dayStart = date.atStartOfDay(ctx.zone).toInstant()
        val dayEnd = date.plusDays(1).atStartOfDay(ctx.zone).toInstant()
        val dayBookings = ctx.bookings.filter { it.startsAt < dayEnd && it.endsAt > dayStart }
        // feature #13 — once the master is at their daily cap, the day is full: offer no slots.
        // dayBookings counts appointments (a multi-service booking is ONE row), which is intended.
        ctx.maxBookingsPerDay?.let { cap -> if (dayBookings.size >= cap) return emptyList() }
        val dayBlocks = ctx.timeBlocks.filter { it.startsAt < dayEnd && it.endsAt > dayStart }

        val stepSeconds = SLOT_STEP_MINUTES * 60
        val effectiveLeadMinutes = maxOf(MIN_LEAD_TIME_MINUTES, ctx.minLeadTimeMinutes)
        val leadTimeCutoff = ctx.now.plus(effectiveLeadMinutes, ChronoUnit.MINUTES)
        val slots = mutableListOf<SlotDto>()

        for (window in availability.windows) {
            val windowStart = date.atTime(window.start).atZone(ctx.zone).toInstant()
            var candidateStart = windowStart
            val blockEnd = date.atTime(window.end).atZone(ctx.zone).toInstant()

            while (!candidateStart.plusSeconds(ctx.durationSeconds).isAfter(blockEnd)) {
                val candidateEnd = candidateStart.plusSeconds(ctx.durationSeconds)
                if (candidateStart >= leadTimeCutoff) {
                    val overlaps = dayBookings.any { b ->
                        b.startsAt < candidateEnd && b.endsAt.plusSeconds(ctx.bufferSeconds) > candidateStart
                    } || dayBlocks.any { b ->
                        b.startsAt < candidateEnd && b.endsAt > candidateStart
                    }
                    if (!overlaps) {
                        // Gap score for smart-recommendation ranking. Score the candidate
                        // ONLY against bookings inside this working window — otherwise a
                        // booking in a later, disconnected window (split-day schedule)
                        // becomes a spurious "next neighbour" and inflates the gap.
                        val windowBookings = dayBookings.filter {
                            it.startsAt < blockEnd && it.endsAt > windowStart
                        }
                        val gapScore = SlotScoring.computeGapScore(
                            candidateStart, candidateEnd, windowBookings,
                            ctx.bufferSeconds, windowStart, blockEnd,
                        )
                        slots.add(SlotDto(candidateStart, candidateEnd, gapScore = gapScore))
                    }
                }
                candidateStart = candidateStart.plusSeconds(stepSeconds)
            }
        }

        return slots
    }

    fun findFirstSlot(ctx: SlotSearchContext, from: LocalDate, lookaheadDays: Int): SlotDto? {
        var date = from
        val limit = from.plusDays(lookaheadDays.toLong())
        while (date.isBefore(limit)) {
            val slots = findSlotsForDay(ctx, date)
            if (slots.isNotEmpty()) return slots.first()
            date = date.plusDays(1)
        }
        return null
    }

    private fun resolveDayForContext(ctx: SlotSearchContext, date: LocalDate): DayAvailability {
        val dow = DayOfWeek.valueOf(date.dayOfWeek.name)
        val windows = ctx.schedulesByDow[dow] ?: emptyList()

        // Build a lightweight MasterProfile-like vacation holder for resolveDayAvailability
        val exception = ctx.exceptionsByDate[date]

        // Vacation check inline (same logic as resolveDayAvailability)
        if (ctx.vacationStart != null && ctx.vacationEnd != null &&
            !date.isBefore(ctx.vacationStart) && !date.isAfter(ctx.vacationEnd)
        ) {
            return DayAvailability(available = false, closedReason = com.qleex.masters.enums.ClosedReason.VACATION)
        }

        // Exception check
        if (exception != null) {
            return when (exception.type) {
                com.qleex.masters.enums.ScheduleExceptionType.DAY_OFF ->
                    DayAvailability(available = false, closedReason = com.qleex.masters.enums.ClosedReason.DAY_OFF)
                com.qleex.masters.enums.ScheduleExceptionType.CUSTOM_HOURS ->
                    DayAvailability(
                        available = true,
                        windows = listOf(TimeWindow(exception.startTime!!, exception.endTime!!)),
                    )
            }
        }

        // Weekly schedule
        if (windows.isEmpty()) {
            return DayAvailability(available = false, closedReason = com.qleex.masters.enums.ClosedReason.NO_SCHEDULE)
        }

        return DayAvailability(available = true, windows = windows)
    }

    fun resolveZoneSafe(timezone: String): ZoneId? =
        try {
            ZoneId.of(timezone)
        } catch (e: java.time.DateTimeException) {
            log.error("Invalid timezone: {}", timezone)
            null
        }
}
