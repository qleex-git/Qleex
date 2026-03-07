package com.qleex.bot

import com.qleex.bookings.enums.BookingStatus
import com.qleex.bookings.repository.BookingRepository
import com.qleex.bot.dto.toNotificationData
import com.qleex.common.outbox.DomainEvent
import com.qleex.common.outbox.OutboxService
import org.slf4j.LoggerFactory
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import org.springframework.transaction.annotation.Transactional
import java.time.Instant

@Component
class ReminderScheduler(
    private val bookingRepository: BookingRepository,
    private val outboxService: OutboxService,
) {
    private val log = LoggerFactory.getLogger(ReminderScheduler::class.java)
    private val activeStatuses = listOf(BookingStatus.PENDING, BookingStatus.CONFIRMED)

    // Idempotent: source of truth is persisted reminder*SentAt timestamp.
    // Query selects only bookings with NULL reminder*SentAt.
    // Window ±5min around target ensures delivery despite scheduler jitter.

    // Runs every 5 minutes; window ±5 min around the 24h mark
    @Scheduled(fixedDelayString = "\${app.scheduling.reminder-24h-delay:300000}")
    @Transactional
    fun send24hReminders() {
        val now = Instant.now()
        val windowStart = now.plusSeconds(23 * 3600L + 55 * 60L)
        val windowEnd = now.plusSeconds(24 * 3600L + 5 * 60L)

        val bookings = bookingRepository.findNeedingReminder24h(windowStart, windowEnd, activeStatuses)
        if (bookings.isEmpty()) return

        log.debug("Sending 24h reminders for {} bookings", bookings.size)
        bookings.forEach { booking ->
            outboxService.publish(DomainEvent.Reminder24h(booking.id!!, booking.toNotificationData()))
            booking.reminder24hSentAt = Instant.now()
            bookingRepository.save(booking)
        }
    }

    // Runs every minute; window ±5 min around the 1h mark
    @Scheduled(fixedDelayString = "\${app.scheduling.reminder-1h-delay:60000}")
    @Transactional
    fun send1hReminders() {
        val now = Instant.now()
        val windowStart = now.plusSeconds(55 * 60L)
        val windowEnd = now.plusSeconds(65 * 60L)

        val bookings = bookingRepository.findNeedingReminder1h(windowStart, windowEnd, activeStatuses)
        if (bookings.isEmpty()) return

        log.debug("Sending 1h reminders for {} bookings", bookings.size)
        bookings.forEach { booking ->
            outboxService.publish(DomainEvent.Reminder1h(booking.id!!, booking.toNotificationData()))
            booking.reminder1hSentAt = Instant.now()
            bookingRepository.save(booking)
        }
    }
}
