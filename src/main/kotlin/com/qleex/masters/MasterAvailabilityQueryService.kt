package com.qleex.masters

import com.qleex.bookings.repository.BookingRepository
import com.qleex.common.exception.BusinessRuleException
import com.qleex.common.exception.NotFoundException
import com.qleex.masters.dto.DayAvailabilityDto
import com.qleex.masters.repository.MasterProfileRepository
import com.qleex.masters.repository.MasterScheduleExceptionRepository
import com.qleex.masters.repository.MasterScheduleRepository
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID

@Service
@Transactional(readOnly = true)
class MasterAvailabilityQueryService(
    private val masterProfileRepository: MasterProfileRepository,
    private val masterScheduleRepository: MasterScheduleRepository,
    private val masterScheduleExceptionRepository: MasterScheduleExceptionRepository,
    private val bookingRepository: BookingRepository,
    // Trailing-default (Spring injects the @Component; positional test constructions stay valid).
    // The /availability day-grid is a public read path — a hidden master must 404 like /slots.
    private val masterVisibilityPolicy: MasterVisibilityPolicy =
        MasterVisibilityPolicy(MasterCatalogProperties()),
) {

    fun getPublicAvailability(masterId: UUID, from: LocalDate, to: LocalDate): List<DayAvailabilityDto> {
        val master = masterProfileRepository.findById(masterId)
            .orElseThrow { NotFoundException("Master not found") }
        if (!masterVisibilityPolicy.isPubliclyVisible(master)) throw NotFoundException("Мастер не найден")

        val maxDays = 90L
        if (java.time.temporal.ChronoUnit.DAYS.between(from, to) > maxDays) {
            throw BusinessRuleException("Maximum range is $maxDays days")
        }

        val masterProfileId = requireNotNull(master.id) { "Loaded MasterProfile has null id" }
        val schedules = masterScheduleRepository.findAllByMasterId(masterProfileId)
        val exceptions = masterScheduleExceptionRepository
            .findAllByMasterIdAndExceptionDateBetween(masterProfileId, from, to)
            .associateBy { it.exceptionDate }

        // feature #13 — a working day whose daily cap is reached is FULLY_BOOKED, not OPEN.
        // The cap is opt-in (individual masters only): when `cap == null` (everyone else) we skip
        // the booking load entirely, so behaviour and query count are identical to schedule-only.
        // Deliberate boundary: a capless day whose every gap happens to be taken still reports OPEN
        // here — the per-service slots endpoint reveals it once a service is picked; we do not run
        // the full slot engine on this hot public path.
        val cap = master.effectiveDailyBookingCap
        val zone = runCatching { ZoneId.of(master.timezone) }.getOrDefault(ZoneId.of("UTC"))
        val bookingsPerDay = if (cap == null) emptyMap() else countBookingsPerDay(masterProfileId, from, to, zone)

        val result = mutableListOf<DayAvailabilityDto>()
        var date = from
        while (!date.isAfter(to)) {
            val dayOfWeek = com.qleex.masters.enums.DayOfWeek.valueOf(date.dayOfWeek.name)
            val dailySchedules = schedules.filter { it.dayOfWeek == dayOfWeek }
            val exception = exceptions[date]

            val availability = resolveDayAvailability(master, date, dailySchedules, exception)
            val status = when {
                !availability.available -> DayAvailabilityDto.DayStatus.CLOSED
                cap != null && (bookingsPerDay[date] ?: 0) >= cap -> DayAvailabilityDto.DayStatus.FULLY_BOOKED
                else -> DayAvailabilityDto.DayStatus.OPEN
            }
            result.add(DayAvailabilityDto(date = date, status = status))
            date = date.plusDays(1)
        }
        return result
    }

    /**
     * One range-load + in-memory bucketing (NOT a per-day COUNT loop), so a capped master's whole
     * 30–90-day grid costs a single query. A booking is counted for every local day it OVERLAPS —
     * `[day-of(startsAt) .. day-of(endsAt − 1ns)]` in the master's zone — which is exactly the
     * `startsAt < dayEnd && endsAt > dayStart` predicate the slot engine uses for the cap (handles
     * midnight-spanning bookings identically), so the grid and the slots endpoint never disagree.
     */
    private fun countBookingsPerDay(masterId: UUID, from: LocalDate, to: LocalDate, zone: ZoneId): Map<LocalDate, Int> {
        val rangeStart = from.atStartOfDay(zone).toInstant()
        val rangeEnd = to.plusDays(1).atStartOfDay(zone).toInstant()
        val counts = HashMap<LocalDate, Int>()
        for (booking in bookingRepository.findPersonalNonCancelledForMastersInRange(setOf(masterId), rangeStart, rangeEnd)) {
            var day = maxOf(from, booking.startsAt.atZone(zone).toLocalDate())
            val lastDay = minOf(to, booking.endsAt.minusNanos(1).atZone(zone).toLocalDate())
            while (!day.isAfter(lastDay)) {
                counts.merge(day, 1, Int::plus)
                day = day.plusDays(1)
            }
        }
        return counts
    }
}
