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
class AutoNoShowScheduler(
    private val bookingRepository: BookingRepository,
    private val outboxService: OutboxService,
) {
    private val log = LoggerFactory.getLogger(AutoNoShowScheduler::class.java)

    companion object {
        const val AUTO_NO_SHOW_DELAY_MINUTES = 30L
    }

    @Scheduled(fixedDelayString = "\${app.scheduling.no-show-delay:300000}")
    @Transactional
    fun markNoShows() {
        val cutoff = Instant.now().minusSeconds(AUTO_NO_SHOW_DELAY_MINUTES * 60)
        val bookings = bookingRepository.findByStatusAndEndsAtBefore(BookingStatus.CONFIRMED, cutoff)
        if (bookings.isEmpty()) return

        log.debug("Auto-marking {} bookings as NO_SHOW", bookings.size)
        bookings.forEach { booking ->
            booking.status = BookingStatus.NO_SHOW
            booking.updatedAt = Instant.now()
            bookingRepository.save(booking)
            outboxService.publish(DomainEvent.AutoNoShow(booking.id!!, booking.toNotificationData()))
        }
    }
}
