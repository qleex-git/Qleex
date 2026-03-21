package com.qleex.chat

import com.qleex.bookings.entity.Booking
import com.qleex.bookings.enums.BookingStatus
import com.qleex.users.entity.User
import org.springframework.stereotype.Component
import java.time.Duration
import java.time.Instant

@Component
class BookingChatPolicy {

    companion object {
        val CHAT_WINDOW_AFTER_COMPLETE: Duration = Duration.ofHours(24)
        val WRITABLE_STATUSES = setOf(
            BookingStatus.CONFIRMED,
            BookingStatus.CLIENT_ARRIVED,
            BookingStatus.COMPLETED,
        )
        val AVAILABLE_STATUSES = setOf(
            BookingStatus.CONFIRMED,
            BookingStatus.CLIENT_ARRIVED,
            BookingStatus.COMPLETED,
        )
    }

    fun isParticipant(user: User, booking: Booking): Boolean {
        return booking.client.id == user.id || booking.master.user.id == user.id
    }

    fun canRead(user: User, booking: Booking): Boolean {
        return isParticipant(user, booking)
    }

    fun canWrite(user: User, booking: Booking, now: Instant): Boolean {
        if (!isParticipant(user, booking)) return false
        if (booking.status !in WRITABLE_STATUSES) return false
        if (booking.status == BookingStatus.COMPLETED) {
            val deadline = chatWritableUntil(booking) ?: return false
            return now.isBefore(deadline)
        }
        return true
    }

    fun chatWritableUntil(booking: Booking): Instant? {
        if (booking.status == BookingStatus.COMPLETED) {
            val completedAt = booking.completedAt ?: booking.autoCompletedAt ?: booking.endsAt
            return completedAt.plus(CHAT_WINDOW_AFTER_COMPLETE)
        }
        if (booking.status in setOf(BookingStatus.CONFIRMED, BookingStatus.CLIENT_ARRIVED)) {
            return null // no deadline yet
        }
        return null
    }

    fun isChatAvailable(booking: Booking, now: Instant): Boolean {
        if (booking.status !in AVAILABLE_STATUSES) return false
        if (booking.status == BookingStatus.COMPLETED) {
            val deadline = chatWritableUntil(booking) ?: return false
            return now.isBefore(deadline)
        }
        return true
    }

    fun senderRole(user: User, booking: Booking): String {
        return if (booking.client.id == user.id) "CLIENT" else "MASTER"
    }
}
