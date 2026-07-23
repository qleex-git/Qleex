package com.qleex.waitlist

import com.qleex.bookings.SlotEngine
import com.qleex.bookings.cyclicScheduleOrNull
import com.qleex.bookings.enums.BookingStatus
import com.qleex.bookings.repository.BookingRepository
import com.qleex.masters.RecurringBreakExpander
import com.qleex.masters.TimeWindow
import com.qleex.masters.repository.MasterProfileRepository
import com.qleex.masters.repository.MasterScheduleExceptionRepository
import com.qleex.masters.repository.MasterScheduleRepository
import com.qleex.masters.repository.MasterServiceRepository
import com.qleex.masters.repository.MasterTimeBlockRepository
import com.qleex.waitlist.entity.WaitlistEntry
import com.qleex.waitlist.enums.WaitlistEntryStatus
import com.qleex.waitlist.repository.WaitlistEntryRepository
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID

@Service
class WaitlistMatchingService(
    private val waitlistRepository: WaitlistEntryRepository,
    private val masterProfileRepository: MasterProfileRepository,
    private val masterServiceRepository: MasterServiceRepository,
    private val masterScheduleRepository: MasterScheduleRepository,
    private val masterScheduleExceptionRepository: MasterScheduleExceptionRepository,
    private val bookingRepository: BookingRepository,
    private val timeBlockRepository: MasterTimeBlockRepository,
    private val slotEngine: SlotEngine,
    private val recurringBreakExpander: RecurringBreakExpander,
    private val clock: Clock,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    fun findMatchingEntries(masterId: UUID, date: LocalDate): List<WaitlistEntry> {
        val entries = waitlistRepository.findAllByMasterIdAndDesiredDateAndStatusOrderByCreatedAtAsc(
            masterId, date, WaitlistEntryStatus.ACTIVE,
        )
        if (entries.isEmpty()) return emptyList()

        val master = masterProfileRepository.findById(masterId).orElse(null) ?: return emptyList()
        val zone = try { ZoneId.of(master.timezone) } catch (_: Exception) { ZoneId.of("UTC") }

        val dayStart = date.atStartOfDay(zone).toInstant()
        val dayEnd = date.plusDays(1).atStartOfDay(zone).toInstant()
        val existingBookings = bookingRepository.findPersonalNonCancelledForMasterOnDay(
            master.id!!, dayStart, dayEnd, BookingStatus.CANCELLED,
        )
        val bookingSlices = existingBookings.map { SlotEngine.BookingSlice(it.startsAt, it.endsAt) }

        val schedules = masterScheduleRepository.findAllByMasterId(master.id!!)
        val schedulesByDow = schedules.groupBy { it.dayOfWeek }
            .mapValues { (_, v) -> v.map { TimeWindow(it.startTime, it.endTime) } }
        val exception = masterScheduleExceptionRepository.findByMasterIdAndExceptionDate(master.id!!, date)
        val exceptionsByDate = if (exception != null) mapOf(date to exception) else emptyMap()
        val blocks = timeBlockRepository.findOverlappingRange(master.id!!, dayStart, dayEnd)
        // T1.5 — add expanded recurring-break windows for the day (inert when the flag is off).
        val blockSlices = blocks.map { SlotEngine.TimeBlockSlice(it.startsAt, it.endsAt) } +
            recurringBreakExpander.expandSlices(master.id!!, dayStart, dayEnd, master.timezone)

        val serviceCache = mutableMapOf<UUID, com.qleex.masters.entity.MasterService?>()

        return entries.filter { entry ->
            val service = serviceCache.getOrPut(entry.service.id!!) {
                masterServiceRepository.findById(entry.service.id!!).orElse(null)
            }
            if (service == null || !service.isActive) return@filter false

            val ctx = SlotEngine.SlotSearchContext(
                zone = zone,
                now = Instant.now(clock),
                durationSeconds = service.durationMinutes * 60L,
                bufferSeconds = master.bufferMinutes * 60L,
                vacationStart = master.vacationStart,
                vacationEnd = master.vacationEnd,
                schedulesByDow = schedulesByDow,
                exceptionsByDate = exceptionsByDate,
                bookings = bookingSlices,
                timeBlocks = blockSlices,
                maxBookingsPerDay = master.effectiveDailyBookingCap, // feature #13
                slotStepMinutes = master.slotStepMinutes.toLong(), // «шаг записи»
                slotType = master.slotType, // «тип слотов»
                cyclicSchedule = master.cyclicScheduleOrNull(), // «цикличный график» (Feature 4)
            )

            val slots = slotEngine.findSlotsForDay(ctx, date)
            if (slots.isEmpty()) return@filter false

            if (entry.desiredTimeFrom != null && entry.desiredTimeTo != null) {
                val windowStart = date.atTime(entry.desiredTimeFrom).atZone(zone).toInstant()
                val windowEnd = date.atTime(entry.desiredTimeTo).atZone(zone).toInstant()
                slots.any { it.startsAt >= windowStart && it.startsAt < windowEnd }
            } else {
                true
            }
        }
    }
}
