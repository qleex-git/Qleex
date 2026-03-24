package com.qleex.bookings

import com.qleex.bookings.dto.SlotDto
import com.qleex.bookings.enums.BookingStatus
import com.qleex.bookings.repository.BookingRepository
import com.qleex.common.exception.BusinessRuleException
import com.qleex.common.exception.NotFoundException
import com.qleex.masters.TimeWindow
import com.qleex.masters.entity.MasterProfile
import com.qleex.masters.enums.ClosedReason
import com.qleex.masters.enums.DayOfWeek
import com.qleex.masters.repository.MasterProfileRepository
import com.qleex.masters.repository.MasterScheduleExceptionRepository
import com.qleex.masters.repository.MasterScheduleRepository
import com.qleex.masters.repository.MasterTimeBlockRepository
import com.qleex.masters.resolveDayAvailability
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID

/**
 * Canonical bookable slot truth -- single source for slot availability.
 *
 * **Owns**: Slot listing (getAvailableSlots) and slot validation (assertBookable).
 * Both paths share the same internal context: schedule, exceptions, bookings,
 * time blocks, buffer rules, service bundle resolution.
 *
 * **Invariant**: A slot returned by getAvailableSlots() MUST be accepted by
 * assertBookable() absent concurrent booking race conditions.
 *
 * **Never**: Booking creation, lifecycle transitions, payment.
 */
@Service
class SlotAvailabilityService(
    private val masterProfileRepository: MasterProfileRepository,
    private val masterScheduleRepository: MasterScheduleRepository,
    private val masterScheduleExceptionRepository: MasterScheduleExceptionRepository,
    private val bookingRepository: BookingRepository,
    private val timeBlockRepository: MasterTimeBlockRepository,
    private val serviceBundleResolver: ServiceBundleResolver,
    private val slotEngine: SlotEngine,
    private val clock: Clock,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    fun getAvailableSlots(masterId: UUID, date: LocalDate, serviceIds: List<UUID>, variantId: UUID? = null): List<SlotDto> {
        val master = masterProfileRepository.findById(masterId)
            .orElseThrow { NotFoundException("Master not found") }

        val bundle = serviceBundleResolver.resolveForSlots(serviceIds, master.id!!, variantId = variantId)

        val zone = resolveZone(master.timezone)
        val ctx = buildDayContext(master, zone, date, bundle.totalDurationSeconds)

        return slotEngine.findSlotsForDay(ctx, date)
    }

    /**
     * Asserts that a specific time window is bookable for the given master.
     * Uses the same schedule/overlap/buffer rules as [getAvailableSlots].
     *
     * @throws BusinessRuleException if the slot is not available
     */
    fun assertBookable(master: MasterProfile, startsAt: Instant, endsAt: Instant) {
        val zone = resolveZone(master.timezone)
        val date = startsAt.atZone(zone).toLocalDate()

        // 1. Validate within schedule (vacation > exception > weekly)
        validateWithinSchedule(master, zone, date, startsAt, endsAt)

        // 2. Check no overlap with existing bookings + buffer
        checkNoOverlap(master, zone, date, startsAt, endsAt)
    }

    // ── Private helpers ──────────────────────────────────────────────────────

    /**
     * Builds a [SlotEngine.SlotSearchContext] scoped to a single day.
     * Loads schedule, exception, bookings, and time blocks for the given date.
     */
    private fun buildDayContext(
        master: MasterProfile,
        zone: ZoneId,
        date: LocalDate,
        durationSeconds: Long,
    ): SlotEngine.SlotSearchContext {
        val dayStart = date.atStartOfDay(zone).toInstant()
        val dayEnd = date.plusDays(1).atStartOfDay(zone).toInstant()

        val existingBookings = bookingRepository.findNonCancelledForMasterOnDay(
            master.id!!, dayStart, dayEnd, BookingStatus.CANCELLED,
        )
        val schedules = masterScheduleRepository.findAllByMasterId(master.id!!)
        val exception = masterScheduleExceptionRepository.findByMasterIdAndExceptionDate(master.id!!, date)
        val blocks = timeBlockRepository.findOverlappingRange(master.id!!, dayStart, dayEnd)

        return SlotEngine.SlotSearchContext(
            zone = zone,
            now = Instant.now(clock),
            durationSeconds = durationSeconds,
            bufferSeconds = master.bufferMinutes * 60L,
            vacationStart = master.vacationStart,
            vacationEnd = master.vacationEnd,
            schedulesByDow = schedules.groupBy { it.dayOfWeek }
                .mapValues { (_, v) -> v.map { TimeWindow(it.startTime, it.endTime) } },
            exceptionsByDate = if (exception != null) mapOf(date to exception) else emptyMap(),
            bookings = existingBookings.map { SlotEngine.BookingSlice(it.startsAt, it.endsAt) },
            timeBlocks = blocks.map { SlotEngine.TimeBlockSlice(it.startsAt, it.endsAt) },
        )
    }

    private fun validateWithinSchedule(
        master: MasterProfile,
        zone: ZoneId,
        date: LocalDate,
        startsAt: Instant,
        endsAt: Instant,
    ) {
        val slotTime = startsAt.atZone(zone).toLocalTime()
        val slotEndTime = endsAt.atZone(zone).toLocalTime()

        val customDayOfWeek = DayOfWeek.valueOf(date.dayOfWeek.name)
        val weeklySchedules = masterScheduleRepository.findAllByMasterIdAndDayOfWeek(master.id!!, customDayOfWeek)
        val exception = masterScheduleExceptionRepository.findByMasterIdAndExceptionDate(master.id!!, date)
        val availability = resolveDayAvailability(master, date, weeklySchedules, exception)

        if (!availability.available) {
            val message = when (availability.closedReason) {
                ClosedReason.VACATION -> "Master is on vacation on this date"
                ClosedReason.DAY_OFF -> "Master has a day off on this date"
                ClosedReason.NO_SCHEDULE -> "Selected time is outside the master's working hours"
                null -> "Selected time is outside the master's working hours"
            }
            throw BusinessRuleException(message)
        }

        val withinWindow = availability.windows.any { w ->
            !slotTime.isBefore(w.start) && !slotEndTime.isAfter(w.end)
        }
        if (!withinWindow) {
            throw BusinessRuleException("Selected time is outside the master's working hours")
        }
    }

    private fun checkNoOverlap(
        master: MasterProfile,
        zone: ZoneId,
        date: LocalDate,
        startsAt: Instant,
        endsAt: Instant,
    ) {
        val dayStart = date.atStartOfDay(zone).toInstant()
        val dayEnd = date.plusDays(1).atStartOfDay(zone).toInstant()
        val existing = bookingRepository.findNonCancelledForMasterOnDay(
            master.id!!, dayStart, dayEnd, BookingStatus.CANCELLED,
        )
        val bufferSeconds = master.bufferMinutes * 60L
        val overlaps = existing.any { b ->
            b.startsAt < endsAt && b.endsAt.plusSeconds(bufferSeconds) > startsAt
        }
        if (overlaps) throw BusinessRuleException("The selected time slot is already taken")

        if (timeBlockRepository.existsOverlapping(master.id!!, startsAt, endsAt)) {
            throw BusinessRuleException("Это время заблокировано мастером")
        }
    }

    private fun resolveZone(timezone: String): ZoneId =
        try {
            ZoneId.of(timezone)
        } catch (e: java.time.DateTimeException) {
            log.error("Invalid timezone in master profile: {}", timezone)
            throw BusinessRuleException("Master has invalid timezone configuration")
        }
}
