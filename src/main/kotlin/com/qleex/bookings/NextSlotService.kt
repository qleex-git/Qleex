package com.qleex.bookings

import com.qleex.bookings.dto.SlotDto
import com.qleex.bookings.enums.SlotType
import com.qleex.bookings.repository.BookingRepository
import com.qleex.common.exception.BusinessRuleException
import com.qleex.common.exception.NotFoundException
import com.qleex.masters.RecurringBreakExpander
import com.qleex.masters.TimeWindow
import com.qleex.masters.entity.MasterService
import com.qleex.masters.repository.MasterProfileRepository
import com.qleex.masters.repository.MasterScheduleExceptionRepository
import com.qleex.masters.repository.MasterScheduleRepository
import com.qleex.masters.repository.MasterServiceRepository
import com.qleex.masters.repository.MasterTimeBlockRepository
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import java.util.UUID

@Service
class NextSlotService(
    private val slotEngine: SlotEngine,
    private val masterProfileRepository: MasterProfileRepository,
    private val masterServiceRepository: MasterServiceRepository,
    private val masterScheduleRepository: MasterScheduleRepository,
    private val masterScheduleExceptionRepository: MasterScheduleExceptionRepository,
    private val bookingRepository: BookingRepository,
    private val timeBlockRepository: MasterTimeBlockRepository,
    private val recurringBreakExpander: RecurringBreakExpander,
    private val clock: Clock,
    // Trailing-default (Spring injects the @Component; positional test constructions ending at clock
    // stay valid). Same public-visibility gate as /slots — the single-master public next-slot path
    // must 404 a hidden master. findNextSlotBatch is internal (already-filtered candidates) so it is
    // deliberately NOT gated here.
    private val masterVisibilityPolicy: com.qleex.masters.MasterVisibilityPolicy =
        com.qleex.masters.MasterVisibilityPolicy(com.qleex.masters.MasterCatalogProperties()),
) {
    private val log = LoggerFactory.getLogger(javaClass)

    companion object {
        const val MAX_LOOKAHEAD_DAYS = 14
    }

    fun findNextSlot(masterId: UUID, serviceId: UUID?): SlotDto? {
        val master = masterProfileRepository.findById(masterId)
            .orElseThrow { NotFoundException("Master not found") }
        if (!masterVisibilityPolicy.isPubliclyVisible(master)) throw NotFoundException("Мастер не найден")

        val services = masterServiceRepository.findAllByMasterIdAndIsActiveTrue(masterId)
        if (services.isEmpty()) return null

        val service = if (serviceId != null) {
            services.find { it.id == serviceId }
                ?: throw BusinessRuleException("Service not found or not active for this master")
        } else {
            services.minByOrNull { it.durationMinutes }!!
        }

        val zone = slotEngine.resolveZoneSafe(master.timezone) ?: return null
        val now = Instant.now(clock)
        val today = now.atZone(zone).toLocalDate()
        val rangeEnd = today.plusDays(MAX_LOOKAHEAD_DAYS.toLong())

        val schedules = masterScheduleRepository.findAllByMasterId(masterId)
        val exceptions = masterScheduleExceptionRepository.findAllByMasterIdAndExceptionDateBetween(
            masterId, today, rangeEnd.minusDays(1),
        )
        val bookingRangeEnd = rangeEnd.atStartOfDay(zone).toInstant()
            .plus(service.durationMinutes.toLong(), ChronoUnit.MINUTES)
            .plusSeconds(master.bufferMinutes * 60L)
        val bookings = bookingRepository.findPersonalNonCancelledForMastersInRange(
            listOf(masterId), now, bookingRangeEnd,
        )
        val blocks = timeBlockRepository.findOverlappingRange(masterId, now, bookingRangeEnd)

        val ctx = SlotEngine.SlotSearchContext(
            zone = zone,
            now = now,
            durationSeconds = service.durationMinutes * 60L,
            bufferSeconds = master.bufferMinutes * 60L,
            vacationStart = master.vacationStart,
            vacationEnd = master.vacationEnd,
            schedulesByDow = schedules.groupBy { it.dayOfWeek }
                .mapValues { (_, v) -> v.map { TimeWindow(it.startTime, it.endTime) } },
            exceptionsByDate = exceptions.associateBy { it.exceptionDate },
            bookings = bookings.map { SlotEngine.BookingSlice(it.startsAt, it.endsAt) },
            // T1.5 — one-off blocks + expanded recurring-break windows (inert when the flag is off).
            timeBlocks = blocks.map { SlotEngine.TimeBlockSlice(it.startsAt, it.endsAt) } +
                recurringBreakExpander.expandSlices(masterId, now, bookingRangeEnd, master.timezone),
            minLeadTimeMinutes = master.minAdvanceMinutes.toLong(),
            maxBookingsPerDay = master.effectiveDailyBookingCap, // feature #13
            slotStepMinutes = master.slotStepMinutes.toLong(), // «шаг записи»
            slotType = master.slotType, // «тип слотов»
            cyclicSchedule = master.cyclicScheduleOrNull(), // «цикличный график» (Feature 4)
        )

        return slotEngine.findFirstSlot(ctx, today, MAX_LOOKAHEAD_DAYS)
    }

    fun findNextSlotBatch(
        masterIds: List<UUID>,
        servicesByMaster: Map<UUID, List<MasterService>>,
        timezones: Map<UUID, String>,
        vacations: Map<UUID, Pair<LocalDate?, LocalDate?>>,
        buffers: Map<UUID, Int>,
        // «Шаг записи» per master (master_profiles.slot_step_minutes). A missing entry falls
        // back to the engine default; callers that have the projection MUST pass it, otherwise
        // the reported "next date" can be one the master's real grid cannot produce.
        slotSteps: Map<UUID, Int>,
        // «Тип слотов» per master (master_profiles.slot_type). Same contract and same
        // reason as slotSteps above: the "next available date" this returns is rendered
        // on the catalog card, so it must be produced by the master's real candidate set.
        // A missing entry falls back to FIXED, the historical grid.
        slotTypes: Map<UUID, SlotType>,
        // «Цикличный график» per master (Feature 4). Missing entry = weekly grid. Must be
        // passed by callers that surface the next-date for cyclic masters (the catalog), or a
        // cyclic master's "next available" would be computed off the ignored weekly rows.
        cyclicSchedules: Map<UUID, SlotEngine.CyclicSchedule?> = emptyMap(),
    ): Map<UUID, Instant?> {
        if (masterIds.isEmpty()) return emptyMap()

        val now = Instant.now(clock)

        // Batch load all data
        val allSchedules = masterScheduleRepository.findAllByMasterIdIn(masterIds)
            .groupBy { it.master.id!! }

        // Compute date range in UTC-based approximation (good enough for exception loading)
        val maxLookahead = MAX_LOOKAHEAD_DAYS.toLong()
        val todayUtc = now.atZone(ZoneId.of("UTC")).toLocalDate()
        val fromDate = todayUtc.minusDays(1) // safety margin for timezone differences
        val toDate = todayUtc.plusDays(maxLookahead + 1)

        val allExceptions = masterScheduleExceptionRepository
            .findAllByMasterIdInAndExceptionDateBetween(masterIds, fromDate, toDate)
            .groupBy { it.master.id!! }

        // Booking range: now to max lookahead + max possible service duration + max buffer
        val maxDurationMinutes = servicesByMaster.values.flatten()
            .maxOfOrNull { it.durationMinutes } ?: 60
        val maxBufferMinutes = buffers.values.maxOrNull() ?: 0
        val bookingRangeEnd = now.plus(maxLookahead + 1, ChronoUnit.DAYS)
            .plus(maxDurationMinutes.toLong(), ChronoUnit.MINUTES)
            .plusSeconds(maxBufferMinutes * 60L)

        val allBookings = bookingRepository.findPersonalNonCancelledForMastersInRange(masterIds, now, bookingRangeEnd)
            .groupBy { it.master.id!! }

        val allTimeBlocks = timeBlockRepository.findOverlappingRange(masterIds, now, bookingRangeEnd)
        // T1.5 — recurring-break slices per master (the timezone map is already available here, unlike
        // the #13 cap below); inert when the flag is off.
        val breakSlicesByMaster = recurringBreakExpander.expandSlicesForMasters(masterIds, now, bookingRangeEnd, timezones)

        return masterIds.associateWith { masterId ->
            val services = servicesByMaster[masterId]
            if (services.isNullOrEmpty()) return@associateWith null

            val service = services.minByOrNull { it.durationMinutes } ?: return@associateWith null
            val tz = timezones[masterId] ?: return@associateWith null
            val zone = slotEngine.resolveZoneSafe(tz) ?: return@associateWith null
            val today = now.atZone(zone).toLocalDate()

            val vacation = vacations[masterId]
            val schedules = allSchedules[masterId] ?: emptyList()
            val exceptions = allExceptions[masterId] ?: emptyList()
            val bookings = allBookings[masterId] ?: emptyList()
            val blocks = allTimeBlocks.filter { it.master.id == masterId }

            val ctx = SlotEngine.SlotSearchContext(
                zone = zone,
                now = now,
                durationSeconds = service.durationMinutes * 60L,
                bufferSeconds = (buffers[masterId] ?: 0) * 60L,
                vacationStart = vacation?.first,
                vacationEnd = vacation?.second,
                schedulesByDow = schedules.groupBy { it.dayOfWeek }
                    .mapValues { (_, v) -> v.map { TimeWindow(it.startTime, it.endTime) } },
                exceptionsByDate = exceptions.associateBy { it.exceptionDate },
                bookings = bookings.map { SlotEngine.BookingSlice(it.startsAt, it.endsAt) },
                timeBlocks = blocks.map { SlotEngine.TimeBlockSlice(it.startsAt, it.endsAt) } +
                    (breakSlicesByMaster[masterId] ?: emptyList()),
                slotStepMinutes = (slotSteps[masterId] ?: SlotEngine.DEFAULT_SLOT_STEP_MINUTES.toInt()).toLong(),
                slotType = slotTypes[masterId] ?: SlotType.FIXED,
                cyclicSchedule = cyclicSchedules[masterId],
                // TODO feature #13 — the catalog "next available date" does not yet honour the daily
                // cap (would need a per-master cap map threaded in from MasterCatalogService). Lowest-
                // impact surface (forward-looking next-date); /slots + the write-guard backstop it.
            )

            slotEngine.findFirstSlot(ctx, today, MAX_LOOKAHEAD_DAYS)?.startsAt
        }
    }
}
