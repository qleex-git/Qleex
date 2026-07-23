package com.qleex.bookings

import com.qleex.bookings.dto.SlotDto
import com.qleex.bookings.entity.Booking
import com.qleex.bookings.enums.BookingStatus
import com.qleex.bookings.repository.BookingRepository
import com.qleex.common.exception.BusinessRuleException
import com.qleex.common.exception.NotFoundException
import com.qleex.masters.RecurringBreakExpander
import com.qleex.masters.TimeWindow
import com.qleex.masters.entity.MasterProfile
import com.qleex.masters.enums.ClosedReason
import com.qleex.masters.enums.DayOfWeek
import com.qleex.masters.repository.MasterProfileRepository
import com.qleex.masters.repository.MasterScheduleExceptionRepository
import com.qleex.masters.repository.MasterScheduleRepository
import com.qleex.masters.repository.MasterTimeBlockRepository
import com.qleex.masters.resolveDayAvailability
import com.qleex.salons.repository.SalonMasterRepository
import com.qleex.salons.repository.SalonMasterScheduleExceptionRepository
import com.qleex.salons.repository.SalonMasterScheduleRepository
import com.qleex.salons.repository.SalonMasterServiceRepository
import com.qleex.salons.repository.SalonMasterTimeBlockRepository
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
@org.springframework.transaction.annotation.Transactional(readOnly = true)
class SlotAvailabilityService(
    private val masterProfileRepository: MasterProfileRepository,
    private val masterScheduleRepository: MasterScheduleRepository,
    private val masterScheduleExceptionRepository: MasterScheduleExceptionRepository,
    private val bookingRepository: BookingRepository,
    private val timeBlockRepository: MasterTimeBlockRepository,
    private val serviceBundleResolver: ServiceBundleResolver,
    private val slotEngine: SlotEngine,
    private val salonMasterRepository: SalonMasterRepository,
    private val salonMasterScheduleRepository: SalonMasterScheduleRepository,
    private val salonMasterServiceRepository: SalonMasterServiceRepository,
    private val salonMasterExceptionRepository: SalonMasterScheduleExceptionRepository,
    private val salonMasterTimeBlockRepository: SalonMasterTimeBlockRepository,
    private val recurringBreakExpander: RecurringBreakExpander,
    private val clock: Clock,
    // Trailing-default (Spring injects the @Component; positional test constructions ending at clock
    // stay valid). Shared public-visibility predicate — a banned / suspended / non-APPROVED / paused
    // master must 404 on /slots exactly as they vanish from the catalog list + detail.
    private val masterVisibilityPolicy: com.qleex.masters.MasterVisibilityPolicy =
        com.qleex.masters.MasterVisibilityPolicy(com.qleex.masters.MasterCatalogProperties()),
) {
    private val log = LoggerFactory.getLogger(javaClass)

    fun getAvailableSlots(masterId: UUID, date: LocalDate, serviceIds: List<UUID>, variantId: UUID? = null): List<SlotDto> {
        val master = masterProfileRepository.findById(masterId)
            .orElseThrow { NotFoundException("Master not found") }
        // Public visibility gate: don't leak slots for a master hidden from the catalog
        // (self-deactivated, banned/suspended account, non-APPROVED/PAUSED profile).
        if (!masterVisibilityPolicy.isPubliclyVisible(master)) throw NotFoundException("Мастер не найден")

        // master was loaded by findById(masterId), so master.id == masterId — use
        // the lookup key directly instead of a force-unwrap on the entity.
        val bundle = serviceBundleResolver.resolveForSlots(serviceIds, masterId, variantId = variantId)

        val zone = resolveZone(master.timezone)
        val ctx = buildDayContext(master, zone, date, bundle.totalDurationSeconds)

        return slotEngine.findSlotsForDay(ctx, date)
    }

    /**
     * Asserts that a specific time window is bookable for the given master.
     * Uses the same schedule/overlap/buffer rules as [getAvailableSlots].
     *
     * ## Whose calendar, whose rules
     *
     * When [salonMaster] is non-null the booking is being taken for a virtual salon
     * master, and the two questions come apart:
     *
     *  - **whose CALENDAR** — the salon master's own weekly schedule, date exceptions,
     *    vacation, cleanup buffer and time blocks. That is exactly what
     *    [getAvailableSlotsForSalonMaster] enumerates from, so passing [salonMaster]
     *    here is what keeps the listed set and the bookable set the same set. Validating
     *    the salon OWNER's window instead (as this method did unconditionally before)
     *    both rejected honestly-offered slots on days the owner does not work and
     *    accepted times the salon master does not work.
     *  - **whose RULES** — the salon (i.e. the owner's `MasterProfile`) still owns the
     *    booking: lead time / max advance, the daily cap, deposit-by-risk, moderation and
     *    tax gates all stay on [master] at their existing call sites.
     *
     * ## Separate calendars (V86)
     *
     * The owner-level overlap check is NOT applied to salon bookings. `master_id` used to
     * conflate "the salon as a business" with "the owner's own chair": two different
     * employees of one owner could never hold overlapping bookings, and the owner's own
     * personal slots vanished whenever any employee was busy — while the read path honestly
     * offered those times, i.e. offered-then-refused, the exact invariant this class exists
     * to hold. Since V86 the calendars are separate: `salon_master_id IS NULL` is the
     * owner's personal calendar, each `SalonMaster` has her own, and the
     * `no_master_double_booking` EXCLUDE carries the matching `salon_master_id IS NULL`
     * predicate. Employee-vs-employee overlap remains guarded by
     * `no_salon_master_double_booking` at the DB level and by
     * [validateWithinSalonMasterCalendar] → [SlotEngine.Violation.BOOKING_OVERLAP] here.
     *
     * @throws BusinessRuleException if the slot is not available
     */
    fun assertBookable(
        master: MasterProfile,
        startsAt: Instant,
        endsAt: Instant,
        excludeBookingId: UUID? = null,
        // Trailing-default: positional constructions and the ~dozen individual-master
        // call sites stay byte-identical in behaviour.
        salonMaster: com.qleex.salons.entity.SalonMaster? = null,
    ) {
        val zone = resolveZone(master.timezone)
        val date = startsAt.atZone(zone).toLocalDate()

        // 1. Validate within schedule (vacation > exception > weekly) — of whoever's
        //    calendar this booking actually occupies.
        if (salonMaster != null) {
            // The salon-master context already carries her own bookings, blocks and buffer,
            // so the engine's BOOKING_OVERLAP verdict IS the overlap check for this path.
            validateWithinSalonMasterCalendar(salonMaster, zone, date, startsAt, endsAt, excludeBookingId)
            return
        }

        validateWithinSchedule(master, zone, date, startsAt, endsAt)

        // 2. Check no overlap on the master's OWN chair + buffer — mirrors the
        //    `no_master_double_booking` EXCLUDE, which since V86 is scoped to
        //    `salon_master_id IS NULL` exactly like this read.
        checkNoOverlap(master, zone, date, startsAt, endsAt, excludeBookingId)
    }

    /**
     * Salon-master half of [assertBookable]. Builds the SAME [SlotEngine.SlotSearchContext]
     * that [getAvailableSlotsForSalonMaster] lists from and asks the engine why the requested
     * window is not bookable — so read and write cannot drift apart by construction.
     */
    private fun validateWithinSalonMasterCalendar(
        salonMaster: com.qleex.salons.entity.SalonMaster,
        zone: ZoneId,
        date: LocalDate,
        startsAt: Instant,
        endsAt: Instant,
        excludeBookingId: UUID?,
    ) {
        val ctx = buildSalonMasterDayContext(
            salonMaster = salonMaster,
            zone = zone,
            date = date,
            durationSeconds = endsAt.epochSecond - startsAt.epochSecond,
            excludeBookingId = excludeBookingId,
        )
        val violation = slotEngine.findViolation(ctx, startsAt, endsAt) ?: return
        throw BusinessRuleException(
            when (violation) {
                SlotEngine.Violation.VACATION -> "Мастер салона в отпуске в этот день"
                SlotEngine.Violation.DAY_OFF -> "У мастера салона выходной в этот день"
                SlotEngine.Violation.NO_SCHEDULE,
                SlotEngine.Violation.OUTSIDE_WINDOW,
                -> "Выбранное время вне рабочих часов мастера салона"
                SlotEngine.Violation.BOOKING_OVERLAP -> "Выбранный временной слот уже занят"
                SlotEngine.Violation.TIME_BLOCK -> "Это время заблокировано мастером салона"
            },
        )
    }

    /**
     * Slot generation for a virtual salon master.
     * Uses SalonMasterSchedule, buffer, vacation, exceptions, and time blocks.
     */
    fun getAvailableSlotsForSalonMaster(
        salonMasterId: UUID,
        date: LocalDate,
        serviceId: UUID,
    ): List<SlotDto> {
        val salonMaster = salonMasterRepository.findById(salonMasterId)
            .orElseThrow { NotFoundException("Мастер салона не найден") }
        if (!salonMaster.isActive) throw BusinessRuleException("Мастер салона неактивен")

        // serviceId is the catalog SalonService UUID — look up the assignment by salonService FK
        val salonService = salonMasterServiceRepository
            .findAllBySalonMasterIdAndIsActiveTrue(salonMasterId)
            .firstOrNull { it.salonService.id == serviceId }
            ?: throw NotFoundException("Услуга не найдена у мастера салона")

        val durationSeconds = salonService.effectiveDurationMinutes() * 60L

        // Resolve timezone from salon owner's master profile
        val ownerProfile = masterProfileRepository.findByUserId(salonMaster.salon.owner.id!!)
            ?: throw BusinessRuleException("Профиль владельца салона не найден")
        val zone = resolveZone(ownerProfile.timezone)

        val ctx = buildSalonMasterDayContext(salonMaster, zone, date, durationSeconds)

        return slotEngine.findSlotsForDay(ctx, date)
    }

    /**
     * Reschedule suggestions for a SALON booking — the first [maxSuggestions] free slots on the
     * assigned salon master's OWN calendar over the next [lookaheadDays], skipping the booking's
     * current start. Routed through [buildSalonMasterDayContext] for the same read/write parity
     * reason as the listing path: [RescheduleSuggestionService] builds its context from
     * `booking.master` (the salon OWNER's profile), so without this a salon booking's suggestions
     * would reflect the owner's calendar/rotation, not the staff member the booking actually sits on.
     */
    fun getRescheduleSuggestionsForSalonMaster(
        booking: Booking,
        maxSuggestions: Int,
        lookaheadDays: Int,
    ): List<SlotDto> {
        val salonMaster = booking.salonMaster ?: return emptyList()
        if (!salonMaster.isActive) return emptyList()
        val ownerProfile = masterProfileRepository.findByUserId(salonMaster.salon.owner.id!!) ?: return emptyList()
        val zone = resolveZone(ownerProfile.timezone)
        val durationSeconds = booking.endsAt.epochSecond - booking.startsAt.epochSecond

        val startDate = Instant.now(clock).atZone(zone).toLocalDate().plusDays(1)
        val endDate = startDate.plusDays(lookaheadDays.toLong())

        val suggestions = mutableListOf<SlotDto>()
        var date = startDate
        while (date.isBefore(endDate) && suggestions.size < maxSuggestions) {
            val ctx = buildSalonMasterDayContext(salonMaster, zone, date, durationSeconds)
            for (slot in slotEngine.findSlotsForDay(ctx, date)) {
                if (slot.startsAt == booking.startsAt) continue
                suggestions.add(slot)
                if (suggestions.size >= maxSuggestions) break
            }
            date = date.plusDays(1)
        }
        return suggestions
    }

    /**
     * The one place a salon master's day is turned into an engine context.
     *
     * Shared by the listing path ([getAvailableSlotsForSalonMaster]) and the write path
     * ([assertBookable] with a salon master) — that sharing IS the read/write parity
     * guarantee, not a convenience.
     */
    private fun buildSalonMasterDayContext(
        salonMaster: com.qleex.salons.entity.SalonMaster,
        zone: ZoneId,
        date: LocalDate,
        durationSeconds: Long,
        excludeBookingId: UUID? = null,
    ): SlotEngine.SlotSearchContext {
        val salonMasterId = salonMaster.id!!
        val schedules = salonMasterScheduleRepository.findAllBySalonMasterId(salonMasterId)
        val dayStart = date.atStartOfDay(zone).toInstant()
        val dayEnd = date.plusDays(1).atStartOfDay(zone).toInstant()
        // Already excludes CANCELLED (see the repository query); excludeBookingId lets the
        // booking being moved/rescheduled step out of its own way.
        val existingBookings = bookingRepository.findBySalonMasterInRange(salonMasterId, dayStart, dayEnd)
            .let { if (excludeBookingId != null) it.filter { b -> b.id != excludeBookingId } else it }
        val exception = salonMasterExceptionRepository.findBySalonMasterIdAndExceptionDate(salonMasterId, date)
        val blocks = salonMasterTimeBlockRepository.findOverlappingRange(salonMasterId, dayStart, dayEnd)

        return SlotEngine.SlotSearchContext(
            zone = zone,
            now = Instant.now(clock),
            durationSeconds = durationSeconds,
            bufferSeconds = salonMaster.bufferMinutes * 60L,
            vacationStart = salonMaster.vacationStart,
            vacationEnd = salonMaster.vacationEnd,
            schedulesByDow = schedules.groupBy { DayOfWeek.valueOf(it.dayOfWeek.name) }
                .mapValues { (_, v) -> v.map { TimeWindow(it.startTime, it.endTime) } },
            exceptionsByDate = if (exception != null) mapOf(date to exception) else emptyMap(),
            bookings = existingBookings.map { SlotEngine.BookingSlice(it.startsAt, it.endsAt) },
            timeBlocks = blocks.map { SlotEngine.TimeBlockSlice(it.startsAt, it.endsAt) },
            // «Шаг записи» + «тип слотов» — the salon master's OWN grid (V84/V85), not the
            // engine default and deliberately not the salon owner's: the owner's profile
            // configures the owner's calendar, not that of every master in the salon.
            //
            // This is the single engine entry point for salon masters — the public
            // /public/salons/{id}/masters/{smId}/slots endpoint, SalonCatalogService's
            // "any master" aggregation and CrossMasterRecoveryService all call it — so
            // no salon surface can end up on a different grid from any other. That is
            // what rules out the "catalog says free, profile cannot book" divergence the
            // individual-master probe had to be fixed for.
            slotStepMinutes = salonMaster.slotStepMinutes.toLong(),
            slotType = salonMaster.slotType,
            // «Сменный/цикличный график» салонного мастера (Feature 4, V91). Единственная точка
            // входа для салона → покрывает и слоты, и assertBookable; расхождения быть не может.
            cyclicSchedule = salonMaster.cyclicScheduleOrNull(),
        )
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

        val existingBookings = bookingRepository.findPersonalNonCancelledForMasterOnDay(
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
            // T1.5 — one-off blocks PLUS expanded recurring-break windows for this day (inert when the
            // feature flag is off → expander returns empty). SlotEngine subtracts them like any block.
            timeBlocks = blocks.map { SlotEngine.TimeBlockSlice(it.startsAt, it.endsAt) } +
                recurringBreakExpander.expandSlices(master.id!!, dayStart, dayEnd, master.timezone),
            // Honour the master's min-advance so listed slots match what
            // createBooking accepts (else a 30-min-out slot is shown then rejected).
            minLeadTimeMinutes = master.minAdvanceMinutes.toLong(),
            // feature #13 — hide all slots on a day already at the master's daily cap (individual
            // masters only; salon-owner caps would be salon-wide → out of scope, see MasterProfile).
            maxBookingsPerDay = master.effectiveDailyBookingCap,
            // «Шаг записи» — the master's own grid cadence (default 15 = legacy behaviour).
            slotStepMinutes = master.slotStepMinutes.toLong(),
            // «Тип слотов» — FIXED (default) = that even grid; PACKED = starts anchored on
            // the ends of the day's existing bookings.
            slotType = master.slotType,
            // «Сменный/цикличный график» (Feature 4) — when set, replaces the weekly grid.
            cyclicSchedule = master.cyclicScheduleOrNull(),
        )
    }

    private fun validateWithinSchedule(
        master: MasterProfile,
        zone: ZoneId,
        date: LocalDate,
        startsAt: Instant,
        endsAt: Instant,
    ) {
        val customDayOfWeek = DayOfWeek.valueOf(date.dayOfWeek.name)
        val weeklySchedules = masterScheduleRepository.findAllByMasterIdAndDayOfWeek(master.id!!, customDayOfWeek)
        val exception = masterScheduleExceptionRepository.findByMasterIdAndExceptionDate(master.id!!, date)
        val availability = resolveDayAvailability(master, date, weeklySchedules, exception)

        if (!availability.available) {
            val message = when (availability.closedReason) {
                ClosedReason.VACATION -> "Мастер в отпуске в этот день"
                ClosedReason.DAY_OFF -> "У мастера выходной в этот день"
                ClosedReason.NO_SCHEDULE -> "Выбранное время вне рабочих часов мастера"
                null -> "Выбранное время вне рабочих часов мастера"
            }
            throw BusinessRuleException(message)
        }

        // Compare as instants on the resolved date (not wall-clock LocalTime): a
        // service whose duration pushes endsAt past midnight wraps toLocalTime() to an
        // early-morning value that would wrongly pass `!slotEndTime.isAfter(w.end)`.
        // Anchoring both edges to `date` makes a next-day end correctly fall outside
        // the same-day window and reject.
        val withinWindow = availability.windows.any { w ->
            val windowStart = date.atTime(w.start).atZone(zone).toInstant()
            val windowEnd = date.atTime(w.end).atZone(zone).toInstant()
            !startsAt.isBefore(windowStart) && !endsAt.isAfter(windowEnd)
        }
        if (!withinWindow) {
            throw BusinessRuleException("Выбранное время вне рабочих часов мастера")
        }
    }

    private fun checkNoOverlap(
        master: MasterProfile,
        zone: ZoneId,
        date: LocalDate,
        startsAt: Instant,
        endsAt: Instant,
        excludeBookingId: UUID? = null,
    ) {
        val dayStart = date.atStartOfDay(zone).toInstant()
        val dayEnd = date.plusDays(1).atStartOfDay(zone).toInstant()
        val existing = bookingRepository.findPersonalNonCancelledForMasterOnDay(
            master.id!!, dayStart, dayEnd, BookingStatus.CANCELLED,
        ).let { bookings ->
            if (excludeBookingId != null) bookings.filter { it.id != excludeBookingId } else bookings
        }
        // NOTE: the cleanup buffer (master.bufferMinutes) is enforced here at
        // READ time only — best-effort. The DB EXCLUDE GIST constraint
        // (no_master_double_booking) rejects only true interval overlap, with NO
        // buffer, so two concurrent createBooking calls for slots that are
        // buffer-minutes apart (but not literally overlapping) can both commit.
        // Hard-guaranteeing the gap would require widening the persisted interval
        // (e.g. a generated ends_at_with_buffer column + the EXCLUDE on it) — a
        // migration on the core anti-double-booking invariant, deferred to a
        // deliberate ops/product decision.
        val bufferSeconds = master.bufferMinutes * 60L
        val overlaps = existing.any { b ->
            b.startsAt < endsAt && b.endsAt.plusSeconds(bufferSeconds) > startsAt
        }
        if (overlaps) throw BusinessRuleException("Выбранный временной слот уже занят")

        if (timeBlockRepository.existsOverlapping(master.id!!, startsAt, endsAt)) {
            throw BusinessRuleException("Это время заблокировано мастером")
        }

        // T1.5 — also reject a booking landing inside a recurring break, so the write-path matches what
        // getAvailableSlots hides (the listed-vs-bookable invariant). Inert when the flag is off.
        val breakSlices = recurringBreakExpander.expandSlices(master.id!!, dayStart, dayEnd, master.timezone)
        if (breakSlices.any { it.startsAt < endsAt && it.endsAt > startsAt }) {
            throw BusinessRuleException("Это время — повторяющийся перерыв мастера")
        }
    }

    private fun resolveZone(timezone: String): ZoneId =
        try {
            ZoneId.of(timezone)
        } catch (e: java.time.DateTimeException) {
            log.error("Invalid timezone in master profile: {}", timezone)
            throw BusinessRuleException("Некорректная конфигурация часового пояса мастера")
        }
}
