package com.qleex.bookings.recurring

import com.qleex.bookings.entity.Booking
import com.qleex.bookings.repository.BookingRepository
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Propagation
import org.springframework.transaction.annotation.Transactional

/**
 * Persists a recurring occurrence in its OWN transaction so the `bookings` GIST
 * exclusion (concurrent-overlap) is handled cleanly.
 *
 * Extracted from [RecurringBookingService.generateSingleOccurrence] (pre-launch
 * audit 2026-06-03). The old code did `bookingRepository.save(...)` inside a
 * try/catch in the `@Transactional processSeriesGeneration` flow. Two bugs:
 *   1. `save()` defers the INSERT to flush/commit, so the GIST violation fired
 *      OUTSIDE the try/catch — the catch never triggered.
 *   2. Catching a `DataIntegrityViolationException` inside the caller's transaction
 *      marks it rollback-only, so the subsequent `skipAndAdvance` save threw
 *      `UnexpectedRollbackException` and the series never advanced.
 *
 * `saveAndFlush` forces the INSERT (and the constraint) here; `REQUIRES_NEW` keeps
 * the rollback contained so the caller's series-advancement transaction stays
 * healthy. Returns null on overlap — the caller skip-and-advances. Mirrors the
 * [com.qleex.bot.ReminderPublisher] cross-bean pattern.
 */
@Service
class RecurringOccurrenceWriter(
    private val bookingRepository: BookingRepository,
) {
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    fun trySaveOccurrence(booking: Booking): Booking? =
        try {
            bookingRepository.saveAndFlush(booking)
        } catch (e: DataIntegrityViolationException) {
            null
        }
}
