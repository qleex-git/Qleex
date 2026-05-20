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

    @Transactional
    fun markBookingNoShow(booking: Booking, now: Instant) {
        booking.status = BookingStatus.NO_SHOW
        booking.updatedAt = now
        booking.noShowAt = now
        bookingRepository.save(booking)
    }

    @Transactional
    fun markArrivalReminderSent(booking: Booking, now: Instant) {
        booking.arrivedReminderSentAt = now
        bookingRepository.save(booking)
    }

    @Transactional
    fun markCompleteReminderSent(booking: Booking, now: Instant) {
        booking.completeReminderSentAt = now
        bookingRepository.save(booking)
    }

    @Transactional
    fun markBookingCompleted(booking: Booking, now: Instant) {
        booking.status = BookingStatus.COMPLETED
        booking.completedAt = now
        booking.autoCompletedAt = now
        booking.updatedAt = now
        bookingRepository.save(booking)
    }

    @Transactional
    fun transitionToArrived(booking: Booking, now: Instant) {
        booking.status = BookingStatus.CLIENT_ARRIVED
        booking.updatedAt = now
        bookingRepository.save(booking)
    }
}
