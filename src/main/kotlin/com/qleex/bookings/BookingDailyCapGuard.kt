package com.qleex.bookings

import com.qleex.bookings.enums.BookingStatus
import com.qleex.bookings.repository.BookingRepository
import com.qleex.common.exception.BusinessRuleException
import com.qleex.masters.entity.MasterProfile
import jakarta.persistence.EntityManager
import org.springframework.stereotype.Component
import java.time.Instant
import java.time.ZoneId
import java.util.UUID

/**
 * Feature #13 (Граница / анти-выгорание) — race-safe enforcement of a master's daily
 * booking cap on the WRITE side (client-initiated create / reschedule).
 *
 * The cap is a **client-side shield**: it stops clients from over-booking a master online.
 * A master's own deliberate actions (walk-in, calendar drag-move) are intentionally NOT
 * capped here — but every non-cancelled booking still counts toward the day total, so
 * [SlotEngine] hides a full day from clients regardless of how it filled up.
 *
 * **Race-safety.** The booking-create path holds NO per-master lock — the only concurrency
 * guard is the gist EXCLUDE constraint, which serializes overlapping intervals, NOT a count.
 * Two concurrent creates on the last allowed slot of a day would each see `count = cap-1`
 * and both commit, exceeding the cap. So this guard takes a `pg_advisory_xact_lock` keyed on
 * (master, epoch-day), held until the transaction commits: concurrent same-(master, day)
 * creates serialize, so the count is exact. The lock auto-releases on commit/rollback.
 *
 * No-op (no lock, no query) when the master has no cap — the common case, so the cap feature
 * adds zero overhead to bookings for masters who never opt in.
 */
@Component
class BookingDailyCapGuard(
    private val bookingRepository: BookingRepository,
    private val entityManager: EntityManager,
) {
    /**
     * @param excludeBookingId a booking being rescheduled — excluded from the count so a
     *   same-day reschedule nets zero (only a reschedule INTO a different full day trips it).
     * @throws BusinessRuleException when the day is already at the cap.
     */
    fun assertWithinDailyCap(master: MasterProfile, startsAt: Instant, excludeBookingId: UUID? = null) {
        // effectiveDailyBookingCap is null for salon owners (the count would be salon-wide) and
        // for masters who never opted in — both are no-ops (the common case).
        val cap = master.effectiveDailyBookingCap ?: return
        val masterId = requireNotNull(master.id) { "master profile not persisted" }
        val zone = ZoneId.of(master.timezone)
        val date = startsAt.atZone(zone).toLocalDate()
        val dayStart = date.atStartOfDay(zone).toInstant()
        val dayEnd = date.plusDays(1).atStartOfDay(zone).toInstant()

        // Serialize concurrent same-(master, day) creates so the count below is exact; held to
        // commit. Hash collisions across masters are harmless — only extra serialization, never
        // a wrong count (the count query is still scoped to this master).
        entityManager.createNativeQuery("SELECT pg_advisory_xact_lock(:k1, :k2)")
            .setParameter("k1", masterId.hashCode())
            .setParameter("k2", date.toEpochDay().toInt())
            .singleResult

        val count = bookingRepository.countNonCancelledForMasterOnDay(
            masterId, dayStart, dayEnd, BookingStatus.CANCELLED, excludeBookingId,
        )
        if (count >= cap) {
            throw BusinessRuleException("Мастер достиг дневного лимита записей ($cap) на эту дату")
        }
    }
}
