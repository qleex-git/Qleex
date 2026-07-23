package com.qleex.bookings

import com.qleex.bookings.dto.SlotDto
import com.qleex.bookings.enums.SlotType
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
        /**
         * Grid step used when the master has not configured one (and for surfaces that
         * cannot carry the per-master value — see [SlotSearchContext.slotStepMinutes]).
         * Matches the `master_profiles.slot_step_minutes` column default, so an existing
         * master's grid is byte-identical to what it was before the setting existed.
         */
        const val DEFAULT_SLOT_STEP_MINUTES = 15L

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
        // «Шаг записи» — the offset between two candidate slot starts, in MINUTES
        // (Long: it is multiplied into seconds below, like every other duration here).
        // Set from MasterProfile.slotStepMinutes; defaults to the engine's historical
        // 15-minute grid so any surface that cannot resolve the master's profile keeps
        // today's behaviour exactly. Each working window (incl. split days and a
        // CUSTOM_HOURS exception window) is stepped independently from its own start,
        // so the grid is anchored on the window, never on midnight.
        val slotStepMinutes: Long = DEFAULT_SLOT_STEP_MINUTES,
        // «Тип слотов» — WHICH starts are enumerated inside a window. FIXED (the
        // default) is the even grid stepped by slotStepMinutes above; PACKED anchors
        // candidates on the ends of the bookings already in the window. Set from
        // MasterProfile.slotType / SalonMaster.slotType. Defaults to FIXED so any
        // surface that cannot resolve the owner keeps today's behaviour exactly.
        // The type changes ONLY the candidate starts — buffer, lead time, the daily
        // cap, time blocks and the DB-level anti-double-booking guard are applied to
        // each candidate identically in both modes.
        val slotType: SlotType = SlotType.FIXED,
        // «Сменный/цикличный график» (Feature 4). When non-null, day availability is
        // computed from this rotation INSTEAD of [schedulesByDow] — a shift pattern
        // (e.g. 2 work / 2 off) that repeats forever from an anchor date, with the same
        // working hours on every work day. Vacation and a per-date exception still win
        // over it (resolved first). Default null = the master keeps a plain weekly grid,
        // byte-identical to today. Every context builder — INCLUDING the catalog probe —
        // must set this the same way, or a cyclic master diverges between surfaces.
        val cyclicSchedule: CyclicSchedule? = null,
    )

    /**
     * A repeating shift rotation: [workDays] consecutive working days, then [offDays]
     * off, forever, phased on [anchor] (day 0 of the cycle = first work day). Working
     * hours are the same window [start]..[end] on every work day. [effectiveFrom]/
     * [effectiveTo] optionally bound when the rotation applies (null = unbounded — the
     * "infinite horizon" that beats a period-bounded competitor schedule).
     */
    data class CyclicSchedule(
        val workDays: Int,
        val offDays: Int,
        val anchor: LocalDate,
        val start: java.time.LocalTime,
        val end: java.time.LocalTime,
        val effectiveFrom: LocalDate? = null,
        val effectiveTo: LocalDate? = null,
    ) {
        val cycleLength: Int get() = workDays + offDays

        /** True when [date] falls on a working day of the rotation (ignores validity bounds). */
        fun isWorkingDay(date: LocalDate): Boolean {
            if (cycleLength <= 0) return false
            // The anchor is the rotation's FIRST work day — nothing is scheduled before it.
            // (Matches the FE preview's `started = diff >= 0` and the product meaning of «дата
            // начала цикла»; without this the engine would offer phased days before the anchor
            // that the master's own preview shows as "not started".)
            if (date.isBefore(anchor)) return false
            val daysSinceAnchor = ChronoUnit.DAYS.between(anchor, date)
            val positionInCycle = (daysSinceAnchor % cycleLength).toInt()
            return positionInCycle < workDays
        }

        /** True when [date] is inside the optional [effectiveFrom]..[effectiveTo] validity window. */
        fun isWithinValidity(date: LocalDate): Boolean =
            (effectiveFrom == null || !date.isBefore(effectiveFrom)) &&
                (effectiveTo == null || !date.isAfter(effectiveTo))
    }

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

        // Defensive floor: a non-positive step would spin the candidate loop forever.
        // Validation + the DB CHECK already bound this to the allowed set.
        val stepSeconds = maxOf(1L, ctx.slotStepMinutes) * 60
        val effectiveLeadMinutes = maxOf(MIN_LEAD_TIME_MINUTES, ctx.minLeadTimeMinutes)
        val leadTimeCutoff = ctx.now.plus(effectiveLeadMinutes, ChronoUnit.MINUTES)
        val slots = mutableListOf<SlotDto>()

        for (window in availability.windows) {
            val windowStart = date.atTime(window.start).atZone(ctx.zone).toInstant()
            val blockEnd = date.atTime(window.end).atZone(ctx.zone).toInstant()

            // Bookings that fall inside THIS working window. Used both to anchor the
            // PACKED candidates and to score gaps — in both cases a booking sitting in
            // a later, disconnected window (split-day schedule) must not participate.
            val windowBookings = dayBookings.filter {
                it.startsAt < blockEnd && it.endsAt > windowStart
            }

            for (candidateStart in candidateStarts(ctx, windowStart, blockEnd, windowBookings, stepSeconds)) {
                val candidateEnd = candidateStart.plusSeconds(ctx.durationSeconds)
                if (candidateStart >= leadTimeCutoff) {
                    val overlaps = dayBookings.any { b ->
                        b.startsAt < candidateEnd && b.endsAt.plusSeconds(ctx.bufferSeconds) > candidateStart
                    } || dayBlocks.any { b ->
                        b.startsAt < candidateEnd && b.endsAt > candidateStart
                    }
                    if (!overlaps) {
                        // Gap score for smart-recommendation ranking.
                        val gapScore = SlotScoring.computeGapScore(
                            candidateStart, candidateEnd, windowBookings,
                            ctx.bufferSeconds, windowStart, blockEnd,
                        )
                        slots.add(SlotDto(candidateStart, candidateEnd, gapScore = gapScore))
                    }
                }
            }
        }

        return slots
    }

    /**
     * The candidate starts «тип слотов» enumerates for one working window, ascending.
     *
     * This is the ONLY thing [SlotType] changes. Whatever comes out here is then put
     * through the identical lead-time / booking-overlap / buffer / time-block filter,
     * so no mode can widen what is bookable — a mode can only propose a different set
     * of starts to test.
     *
     * Every candidate is guaranteed to fit the window (`start + duration <= windowEnd`)
     * and to start no earlier than the window.
     */
    private fun candidateStarts(
        ctx: SlotSearchContext,
        windowStart: Instant,
        windowEnd: Instant,
        windowBookings: List<BookingSlice>,
        stepSeconds: Long,
    ): List<Instant> {
        val fits = { start: Instant ->
            !start.isBefore(windowStart) && !start.plusSeconds(ctx.durationSeconds).isAfter(windowEnd)
        }
        return when (ctx.slotType) {
            // Even grid anchored on the window start — byte-identical to the loop this
            // replaced: same first candidate, same increment, same termination test.
            SlotType.FIXED ->
                generateSequence(windowStart) { it.plusSeconds(stepSeconds) }
                    .takeWhile { !it.plusSeconds(ctx.durationSeconds).isAfter(windowEnd) }
                    .toList()

            // "Прилипание": the window start (the day has to be able to begin) plus the
            // first legal moment after each booking already in the window. `+ buffer`
            // because a start earlier than that would be rejected by the overlap test
            // below anyway — anchoring on the raw end would just emit a dead candidate.
            // No bookings yet → exactly one candidate, the window start (see [SlotType.PACKED]).
            SlotType.PACKED -> {
                val anchors = windowBookings.map { it.endsAt.plusSeconds(ctx.bufferSeconds) }
                (listOf(windowStart) + anchors).filter(fits).distinct().sorted()
            }
        }
    }

    /**
     * Why a given [startsAt, endsAt) is NOT bookable inside [ctx], or `null` when it is.
     *
     * The write-path counterpart of [findSlotsForDay]: it re-uses the very same day
     * resolution (vacation > exception > weekly window) and the very same overlap /
     * buffer / time-block predicates, so a caller that builds ONE context and asks both
     * questions cannot get a "listed but unbookable" (or "bookable but never listed")
     * divergence out of the engine.
     *
     * Deliberately NOT checked here: lead time, max-advance and the daily cap. Those are
     * policy owned by the party taking the booking, not properties of the calendar being
     * validated — the caller applies them (see `BookingService.validateBookingLeadTime`
     * and `BookingDailyCapGuard`).
     */
    fun findViolation(ctx: SlotSearchContext, startsAt: Instant, endsAt: Instant): Violation? {
        val date = startsAt.atZone(ctx.zone).toLocalDate()
        val availability = resolveDayForContext(ctx, date)
        if (!availability.available) {
            return when (availability.closedReason) {
                com.qleex.masters.enums.ClosedReason.VACATION -> Violation.VACATION
                com.qleex.masters.enums.ClosedReason.DAY_OFF -> Violation.DAY_OFF
                else -> Violation.NO_SCHEDULE
            }
        }

        // Anchored to instants on `date` rather than wall-clock LocalTime, for the same
        // reason validateWithinSchedule is: a duration that pushes the end past midnight
        // must fall OUTSIDE the same-day window, not wrap to an early-morning value.
        val withinWindow = availability.windows.any { w ->
            val windowStart = date.atTime(w.start).atZone(ctx.zone).toInstant()
            val windowEnd = date.atTime(w.end).atZone(ctx.zone).toInstant()
            !startsAt.isBefore(windowStart) && !endsAt.isAfter(windowEnd)
        }
        if (!withinWindow) return Violation.OUTSIDE_WINDOW

        // Same asymmetric buffer as the listing path: the cleanup buffer extends the END of
        // an existing booking, so a new booking may start exactly `buffer` after it ends.
        val overlapsBooking = ctx.bookings.any { b ->
            b.startsAt < endsAt && b.endsAt.plusSeconds(ctx.bufferSeconds) > startsAt
        }
        if (overlapsBooking) return Violation.BOOKING_OVERLAP

        val overlapsBlock = ctx.timeBlocks.any { b -> b.startsAt < endsAt && b.endsAt > startsAt }
        if (overlapsBlock) return Violation.TIME_BLOCK

        return null
    }

    enum class Violation { VACATION, DAY_OFF, NO_SCHEDULE, OUTSIDE_WINDOW, BOOKING_OVERLAP, TIME_BLOCK }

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

        // Cyclic/shift rotation (Feature 4). When configured it REPLACES the weekly grid:
        // a work day opens the rotation's window, an off day (or a date outside the
        // validity bounds) is simply not scheduled. Vacation and per-date exceptions were
        // already resolved above, so they still override the rotation.
        val cyclic = ctx.cyclicSchedule
        if (cyclic != null) {
            return if (cyclic.isWithinValidity(date) && cyclic.isWorkingDay(date)) {
                DayAvailability(available = true, windows = listOf(TimeWindow(cyclic.start, cyclic.end)))
            } else {
                DayAvailability(available = false, closedReason = com.qleex.masters.enums.ClosedReason.NO_SCHEDULE)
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
