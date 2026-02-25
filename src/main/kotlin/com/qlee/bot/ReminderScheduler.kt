package com.qlee.bot

import com.qlee.bookings.enums.BookingStatus
import com.qlee.bookings.repository.BookingRepository
import com.qlee.bot.dto.toNotificationData
import org.slf4j.LoggerFactory
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import org.springframework.transaction.annotation.Transactional
import java.time.Instant

@Component
class ReminderScheduler(
    private val bookingRepository: BookingRepository,
    private val notificationService: NotificationService,
) {
    private val log = LoggerFactory.getLogger(ReminderScheduler::class.java)
    private val activeStatuses = listOf(BookingStatus.PENDING, BookingStatus.CONFIRMED)

    // Runs every 5 minutes; window ±5 min around the 24h mark
    @Scheduled(fixedDelay = 300_000)
    @Transactional
    fun send24hReminders() {
        val now = Instant.now()
        val windowStart = now.plusSeconds(23 * 3600L + 55 * 60L)
        val windowEnd = now.plusSeconds(24 * 3600L + 5 * 60L)

        val bookings = bookingRepository.findNeedingReminder24h(windowStart, windowEnd, activeStatuses)
        if (bookings.isEmpty()) return

        log.debug("Sending 24h reminders for {} bookings", bookings.size)
        bookings.forEach { booking ->
            // Снимаем данные внутри @Transactional — lazy-ассоциации загружены.
            val data = booking.toNotificationData()
            notificationService.notifyReminder(data, hoursAhead = 24)
            booking.reminder24hSentAt = Instant.now()
            bookingRepository.save(booking)
        }
    }

    // Runs every minute; window ±5 min around the 1h mark
    @Scheduled(fixedDelay = 60_000)
    @Transactional
    fun send1hReminders() {
        val now = Instant.now()
        val windowStart = now.plusSeconds(55 * 60L)
        val windowEnd = now.plusSeconds(65 * 60L)

        val bookings = bookingRepository.findNeedingReminder1h(windowStart, windowEnd, activeStatuses)
        if (bookings.isEmpty()) return

        log.debug("Sending 1h reminders for {} bookings", bookings.size)
        bookings.forEach { booking ->
            val data = booking.toNotificationData()
            notificationService.notifyReminder(data, hoursAhead = 1)
            booking.reminder1hSentAt = Instant.now()
            bookingRepository.save(booking)
        }
    }
}
