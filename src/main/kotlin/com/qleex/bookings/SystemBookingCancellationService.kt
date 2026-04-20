package com.qleex.bookings

import com.qleex.bookings.entity.Booking
import com.qleex.bookings.enums.BookingStatus
import com.qleex.bookings.enums.CancelledBy
import com.qleex.bookings.repository.BookingRepository
import com.qleex.bot.dto.toNotificationData
import com.qleex.common.outbox.DomainEvent
import com.qleex.common.outbox.OutboxService
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Clock
import java.time.Instant
import java.util.UUID

@Service
class SystemBookingCancellationService(
    private val bookingRepository: BookingRepository,
    private val bookingFundingReversalService: BookingFundingReversalService,
    private val outboxService: OutboxService,
    private val clock: Clock,
) {
    @Transactional
    fun cancelBookings(bookings: List<Booking>, reason: String): List<UUID> {
        val cancelled = mutableListOf<UUID>()
        for (b in bookings) {
            if (b.status !in listOf(BookingStatus.PENDING, BookingStatus.CONFIRMED)) continue
            val now = Instant.now(clock)
            b.status = BookingStatus.CANCELLED
            b.cancelledBy = CancelledBy.SYSTEM
            b.cancelReason = reason
            b.cancelledAt = now
            b.updatedAt = now
            bookingRepository.save(b)
            bookingFundingReversalService.reverse(b, CancelledBy.SYSTEM, false)
            outboxService.publish(DomainEvent.BookingCancelled(b.id!!, b.toNotificationData()))
            cancelled.add(b.id!!)
        }
        return cancelled
    }
}
