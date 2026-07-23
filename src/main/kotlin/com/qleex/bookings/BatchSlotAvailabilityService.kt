package com.qleex.bookings

import com.qleex.bookings.dto.SlotDto
import com.qleex.bookings.enums.SlotType
import com.qleex.bookings.repository.BookingRepository
import com.qleex.masters.RecurringBreakExpander
import com.qleex.masters.TimeWindow
import com.qleex.masters.repository.MasterScheduleExceptionRepository
import com.qleex.masters.repository.MasterScheduleRepository
import com.qleex.masters.repository.MasterTimeBlockRepository
import org.springframework.stereotype.Service
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.temporal.ChronoUnit
import java.util.UUID

/**
 * Per-master slot probe: everything [SlotEngine] needs that is master-specific.
 * The caller resolves the probe duration (e.g. shortest active service for the
 * catalog, or the chosen service for `/any-master`) so this service stays
 * policy-free — it only batch-loads schedule/booking data and runs the engine.
 */
data class MasterSlotProbe(
    val masterId: UUID,
    val zone: ZoneId,
    val durationSeconds: Long,
    val bufferSeconds: Long,
    val vacationStart: LocalDate?,
    val vacationEnd: LocalDate?,
    // feature #13 — daily cap (= master.effectiveDailyBookingCap; null = unlimited/salon/not-set).
    val maxBookingsPerDay: Int? = null,
    // «Шаг записи» in minutes (= master.slotStepMinutes). Defaults to the engine's
    // 15-minute grid for callers that only have a projection without the column.
    val slotStepMinutes: Long = SlotEngine.DEFAULT_SLOT_STEP_MINUTES,
    // «Тип слотов» (= master.slotType). Defaults to FIXED — the historical grid — for
    // callers that only have a projection without the column. Must travel with the step:
    // a probe on the wrong TYPE invents starts the master's real grid never offers,
    // exactly like a probe on the wrong step does.
    val slotType: SlotType = SlotType.FIXED,
    // «Сменный/цикличный график» (Feature 4). Set by MasterCatalogService from the master's
    // cyclic config so the catalog's real-slot probe matches the master's profile — a cyclic
    // master must not show a false "free today". Null (default) = weekly grid.
    val cyclicSchedule: SlotEngine.CyclicSchedule? = null,
)

/**
 * Shared batch availability engine. Given a set of [MasterSlotProbe]s and a
 * date, batch-loads schedules / exceptions / bookings / time-blocks for all of
 * them in four queries and computes real free slots per master via [SlotEngine].
 *
 * Extracted from [AnyMasterSlotService] so both the "any-master" slot endpoint
 * and the availability-aware masters catalog share ONE booking-range +
 * context-building code path (the subtle, race-prone part). Slot results are in
 * each master's own timezone, ascending by start time.
 */
@Service
class BatchSlotAvailabilityService(
    private val masterScheduleRepository: MasterScheduleRepository,
    private val masterScheduleExceptionRepository: MasterScheduleExceptionRepository,
    private val timeBlockRepository: MasterTimeBlockRepository,
    private val bookingRepository: BookingRepository,
    private val slotEngine: SlotEngine,
    private val recurringBreakExpander: RecurringBreakExpander,
    private val clock: Clock,
) {
    /**
     * @return map of masterId → free [SlotDto]s on [date] (ASC), only for probes
     *   that have at least the schedule context to compute; masters with no
     *   availability map to an empty list. Probe order is not preserved (use the map).
     */
    fun computeDaySlots(probes: List<MasterSlotProbe>, date: LocalDate): Map<UUID, List<SlotDto>> {
        if (probes.isEmpty()) return emptyMap()

        val ids = probes.map { it.masterId }

        val schedulesByMaster = masterScheduleRepository.findAllByMasterIdIn(ids)
            .groupBy { it.master.id!! }
        val exceptionsByMaster = masterScheduleExceptionRepository
            .findAllByMasterIdInAndExceptionDateBetween(ids, date, date)
            .groupBy { it.master.id!! }

        // Booking/time-block range: the day ± a safety margin sized by the widest
        // probe duration + buffer (UTC-based; per-day filtering happens in the engine).
        // Identical math to the original AnyMasterSlotService loader.
        val maxDurationSeconds = probes.maxOf { it.durationSeconds }
        val maxBufferSeconds = probes.maxOf { it.bufferSeconds }
        val rangeStart = date.atStartOfDay(ZoneOffset.UTC).toInstant().minus(1, ChronoUnit.DAYS)
        val rangeEnd = date.plusDays(2).atStartOfDay(ZoneOffset.UTC).toInstant()
            .plusSeconds(maxDurationSeconds)
            .plusSeconds(maxBufferSeconds)

        val bookingsByMaster = bookingRepository.findPersonalNonCancelledForMastersInRange(ids, rangeStart, rangeEnd)
            .groupBy { it.master.id!! }
        val timeBlocksByMaster = timeBlockRepository.findOverlappingRange(ids, rangeStart, rangeEnd)
            .groupBy { it.master.id!! }
        // T1.5 — recurring-break slices per master (each probe carries its zone); inert when off.
        val breakSlicesByMaster = recurringBreakExpander.expandSlicesForMasters(
            ids, rangeStart, rangeEnd, probes.associate { it.masterId to it.zone.id },
        )

        val now = Instant.now(clock)

        return probes.associate { probe ->
            val mid = probe.masterId
            val schedules = schedulesByMaster[mid] ?: emptyList()
            val exceptions = exceptionsByMaster[mid] ?: emptyList()
            val bookings = bookingsByMaster[mid] ?: emptyList()
            val blocks = timeBlocksByMaster[mid] ?: emptyList()

            val ctx = SlotEngine.SlotSearchContext(
                zone = probe.zone,
                now = now,
                durationSeconds = probe.durationSeconds,
                bufferSeconds = probe.bufferSeconds,
                vacationStart = probe.vacationStart,
                vacationEnd = probe.vacationEnd,
                schedulesByDow = schedules.groupBy { it.dayOfWeek }
                    .mapValues { (_, v) -> v.map { TimeWindow(it.startTime, it.endTime) } },
                exceptionsByDate = exceptions.associateBy { it.exceptionDate },
                bookings = bookings.map { SlotEngine.BookingSlice(it.startsAt, it.endsAt) },
                timeBlocks = blocks.map { SlotEngine.TimeBlockSlice(it.startsAt, it.endsAt) } +
                    (breakSlicesByMaster[mid] ?: emptyList()),
                maxBookingsPerDay = probe.maxBookingsPerDay,
                slotStepMinutes = probe.slotStepMinutes,
                slotType = probe.slotType,
                cyclicSchedule = probe.cyclicSchedule,
            )

            mid to slotEngine.findSlotsForDay(ctx, date)
        }
    }
}
