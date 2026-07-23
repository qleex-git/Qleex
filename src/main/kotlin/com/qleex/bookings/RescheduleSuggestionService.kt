package com.qleex.bookings

import com.qleex.bookings.dto.SlotDto
import com.qleex.bookings.entity.Booking
import com.qleex.bookings.repository.BookingRepository
import com.qleex.masters.RecurringBreakExpander
import com.qleex.masters.TimeWindow
import com.qleex.masters.repository.MasterScheduleExceptionRepository
import com.qleex.masters.repository.MasterScheduleRepository
import com.qleex.masters.repository.MasterTimeBlockRepository
import org.springframework.stereotype.Service
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.temporal.ChronoUnit

@Service
class RescheduleSuggestionService(
    private val bookingRepository: BookingRepository,
    private val masterScheduleRepository: MasterScheduleRepository,
    private val masterScheduleExceptionRepository: MasterScheduleExceptionRepository,
    private val timeBlockRepository: MasterTimeBlockRepository,
    private val slotEngine: SlotEngine,
    private val recurringBreakExpander: RecurringBreakExpander,
    private val slotAvailabilityService: SlotAvailabilityService,
    private val clock: Clock,
) {
    companion object {
        const val MAX_SUGGESTIONS = 5
        const val LOOKAHEAD_DAYS = 7
    }

    fun getSuggestions(booking: Booking): List<SlotDto> {
        // A salon booking sits on the salon master's calendar, not the owner's `booking.master`
        // profile the individual path below reads — route it through the single salon context
        // builder so suggestions match the staff member's actual weekly/cyclic availability.
        booking.salonMaster?.let {
            return slotAvailabilityService.getRescheduleSuggestionsForSalonMaster(
                booking, MAX_SUGGESTIONS, LOOKAHEAD_DAYS,
            )
        }

        val master = booking.master
        val zone = slotEngine.resolveZoneSafe(master.timezone) ?: return emptyList()
        val now = Instant.now(clock)

        val durationSeconds = Duration.between(booking.startsAt, booking.endsAt).seconds
        val bufferSeconds = master.bufferMinutes * 60L

        val minAt = now.plus(master.minAdvanceMinutes.toLong(), ChronoUnit.MINUTES)
        val tomorrow = now.atZone(zone).toLocalDate().plusDays(1)
        val startDate = maxOf(tomorrow, minAt.atZone(zone).toLocalDate())
        val endDate = startDate.plusDays(LOOKAHEAD_DAYS.toLong())

        val rangeStart = startDate.atStartOfDay(zone).toInstant()
        val rangeEnd = endDate.atStartOfDay(zone).toInstant()
            .plusSeconds(durationSeconds)
            .plusSeconds(bufferSeconds)

        val schedules = masterScheduleRepository.findAllByMasterId(master.id!!)
        val schedulesByDow = schedules.groupBy { it.dayOfWeek }
            .mapValues { (_, list) -> list.map { TimeWindow(it.startTime, it.endTime) } }

        val exceptions = masterScheduleExceptionRepository.findAllByMasterIdAndExceptionDateBetween(
            master.id!!, startDate, endDate.minusDays(1),
        ).associateBy { it.exceptionDate }

        val bookings = bookingRepository.findPersonalNonCancelledForMastersInRange(
            listOf(master.id!!), rangeStart, rangeEnd,
        ).map { SlotEngine.BookingSlice(it.startsAt, it.endsAt) }

        // T1.5 — one-off blocks + expanded recurring-break windows (inert when the flag is off).
        val timeBlocks = timeBlockRepository.findOverlappingRange(master.id!!, rangeStart, rangeEnd)
            .map { SlotEngine.TimeBlockSlice(it.startsAt, it.endsAt) } +
            recurringBreakExpander.expandSlices(master.id!!, rangeStart, rangeEnd, master.timezone)

        val ctx = SlotEngine.SlotSearchContext(
            zone = zone,
            now = now,
            durationSeconds = durationSeconds,
            bufferSeconds = bufferSeconds,
            vacationStart = master.vacationStart,
            vacationEnd = master.vacationEnd,
            schedulesByDow = schedulesByDow,
            exceptionsByDate = exceptions,
            bookings = bookings,
            timeBlocks = timeBlocks,
            // feature #13 — hide full days from reschedule suggestions. NB: this counts ALL of a
            // day's bookings incl. the one being rescheduled, so same-day suggestions are suppressed
            // when the current day is itself at cap (you'd move to another day anyway); the write-side
            // reject does the exact within-day net-zero check via excludeBookingId.
            maxBookingsPerDay = master.effectiveDailyBookingCap,
            slotStepMinutes = master.slotStepMinutes.toLong(), // «шаг записи»
            slotType = master.slotType, // «тип слотов»
            cyclicSchedule = master.cyclicScheduleOrNull(), // «цикличный график» (Feature 4)
        )

        val suggestions = mutableListOf<SlotDto>()
        var date = startDate
        while (date.isBefore(endDate) && suggestions.size < MAX_SUGGESTIONS) {
            val daySlots = slotEngine.findSlotsForDay(ctx, date)
                .filter { it.startsAt != booking.startsAt }
            for (slot in daySlots) {
                suggestions.add(slot)
                if (suggestions.size >= MAX_SUGGESTIONS) break
            }
            date = date.plusDays(1)
        }

        return suggestions
    }
}
