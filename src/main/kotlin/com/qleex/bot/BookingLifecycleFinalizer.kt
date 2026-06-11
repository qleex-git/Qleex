package com.qleex.bot

import com.qleex.bookings.entity.Booking
import com.qleex.bookings.enums.BookingStatus
import com.qleex.bookings.repository.BookingRepository
import org.springframework.stereotype.Component
import org.springframework.transaction.annotation.Transactional
import java.time.Instant

/**
 * B5 — extracted from [AutoBookingLifecycleScheduler] so the `@Transactional`
 * boundary actually activates.
 *
 * Self-invocation (`this.markBookingNoShow(...)` inside the same scheduler
 * class) bypasses Spring's CGLIB proxy entirely. The `@Transactional`
 * annotation is therefore a silent no-op when invoked from the scheduler's
 * own iterator methods — the per-booking persist runs in the ambient
 * transaction (none, in this scheduler's design) instead of a fresh one.
 *
 * Moving these mutation methods into a separate `@Component` and injecting
 * the bean back into the scheduler makes the call go through the proxy.
 * Each `mark*` invocation now runs in its own transaction, isolated from
 * its siblings; a per-item DB blip rolls back ONLY that booking's state,
 * not the whole batch.
 *
 * No new business logic — pure mechanical extraction. The scheduler keeps
 * the iteration + payment-action orchestration; this bean owns persistence.
 */
@Component
class BookingLifecycleFinalizer(
    private val bookingRepository: BookingRepository,
) {

    // Each mutation RE-READS the booking under a pessimistic lock
    // (findByIdForUpdate) instead of merging the scheduler's detached, possibly
    // stale entity. The scheduler reads rows outside any transaction, so between
    // its read and this write a master/client can have completed / cancelled /
    // marked-arrived the booking via the lock-serialised manual path. Blindly
    // save()-ing the stale entity would clobber that terminal state (e.g.
    // overwrite an attended COMPLETED booking with NO_SHOW → wrong no-show
    // capture + client strike). The status guard makes a concurrent change a
    // no-op; the boolean return lets the scheduler skip its follow-up
    // payment/outbox/audit side-effects when the transition didn't apply.

    @Transactional
    fun markBookingNoShow(booking: Booking, now: Instant): Boolean {
        val fresh = bookingRepository.findByIdForUpdate(booking.id!!).orElse(null) ?: return false
        if (fresh.status != BookingStatus.CONFIRMED) return false
        fresh.status = BookingStatus.NO_SHOW
        fresh.updatedAt = now
        fresh.noShowAt = now
        bookingRepository.save(fresh)
        return true
    }

    @Transactional
    fun markArrivalReminderSent(booking: Booking, now: Instant) {
        val fresh = bookingRepository.findByIdForUpdate(booking.id!!).orElse(null) ?: return
        fresh.arrivedReminderSentAt = now
        bookingRepository.save(fresh)
    }

    @Transactional
    fun markCompleteReminderSent(booking: Booking, now: Instant) {
        val fresh = bookingRepository.findByIdForUpdate(booking.id!!).orElse(null) ?: return
        fresh.completeReminderSentAt = now
        bookingRepository.save(fresh)
    }

    @Transactional
    fun markBookingCompleted(booking: Booking, now: Instant): Boolean {
        val fresh = bookingRepository.findByIdForUpdate(booking.id!!).orElse(null) ?: return false
        if (fresh.status != BookingStatus.CLIENT_ARRIVED) return false
        fresh.status = BookingStatus.COMPLETED
        fresh.completedAt = now
        fresh.autoCompletedAt = now
        fresh.updatedAt = now
        bookingRepository.save(fresh)
        return true
    }

    @Transactional
    fun transitionToArrived(booking: Booking, now: Instant): Boolean {
        val fresh = bookingRepository.findByIdForUpdate(booking.id!!).orElse(null) ?: return false
        if (fresh.status != BookingStatus.CONFIRMED) return false
        fresh.status = BookingStatus.CLIENT_ARRIVED
        fresh.updatedAt = now
        bookingRepository.save(fresh)
        return true
    }
}
