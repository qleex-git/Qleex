package com.qleex.bot

import com.qleex.bookings.entity.Booking
import com.qleex.bookings.repository.BookingRepository
import com.qleex.bot.dto.BookingNotificationData
import com.qleex.common.outbox.DomainEvent
import com.qleex.common.outbox.OutboxService
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Instant

/**
 * Atomically marks a booking as reminded AND publishes the reminder DomainEvent.
 *
 * Extracted from [ReminderScheduler] (Audit-2026-05-09 finding B3): when these
 * methods lived inside the scheduler, the scheduler invoked them via `this.` —
 * Spring AOP doesn't proxy self-invocation, so `@Transactional` was silently
 * ignored, and `booking.reminder*SentAt = now` could commit while the outbox
 * publish failed, leaving the row marked-but-not-sent forever (no retry path).
 *
 * Publishing as a separate `@Service` forces all calls through the proxied bean
 * reference, so save() + outbox.publish() either both commit (booking marked +
 * downstream notification published) or both roll back (next tick re-attempts).
 */
@Service
class ReminderPublisher(
    private val bookingRepository: BookingRepository,
    private val outboxService: OutboxService,
) {

    @Transactional
    fun publishReminder24h(booking: Booking, data: BookingNotificationData, now: Instant) {
        booking.reminder24hSentAt = now
        bookingRepository.save(booking)
        outboxService.publish(DomainEvent.Reminder24h(booking.id!!, data))
    }

    @Transactional
    fun publishReminder1h(booking: Booking, data: BookingNotificationData, now: Instant) {
        booking.reminder1hSentAt = now
        bookingRepository.save(booking)
        outboxService.publish(DomainEvent.Reminder1h(booking.id!!, data))
    }
}
