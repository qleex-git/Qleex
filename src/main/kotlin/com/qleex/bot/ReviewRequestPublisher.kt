package com.qleex.bot

import com.qleex.bookings.repository.BookingRepository
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Propagation
import org.springframework.transaction.annotation.Transactional
import java.time.Instant
import java.util.UUID

/**
 * Marks a booking as review-request-handled. REQUIRES_NEW so each booking's mark
 * commits independently of the scheduler loop — one failed mark doesn't roll back
 * the whole tick, and a delivered request is never re-sent (idempotency by
 * `review_request_sent_at`). Reloads the row by id (the scheduler's entities are
 * detached) and sets the marker only — never on a quiet-hours drop (the scheduler
 * skips calling this for DROP_QUIET_HOURS so the next tick retries).
 */
@Service
class ReviewRequestPublisher(
    private val bookingRepository: BookingRepository,
) {
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    fun markHandled(bookingId: UUID, now: Instant) {
        val booking = bookingRepository.findById(bookingId).orElse(null) ?: return
        booking.reviewRequestSentAt = now
        bookingRepository.save(booking)
    }
}
