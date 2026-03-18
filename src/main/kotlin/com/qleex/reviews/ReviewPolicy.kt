package com.qleex.reviews

import com.qleex.bookings.entity.Booking
import com.qleex.bookings.enums.BookingStatus
import com.qleex.reviews.entity.Review
import java.time.Instant
import java.time.temporal.ChronoUnit

object ReviewPolicy {
    const val REVIEW_WINDOW_DAYS = 30L
    const val REPLY_EDIT_WINDOW_HOURS = 24L

    fun canCreate(booking: Booking, hasReview: Boolean, now: Instant): Boolean {
        if (booking.status != BookingStatus.COMPLETED) return false
        if (hasReview) return false
        val deadline = reviewDeadline(booking) ?: return false
        return !now.isAfter(deadline)
    }

    fun reviewDeadline(booking: Booking): Instant? {
        val completedAt = booking.completedAt ?: return null
        return completedAt.plus(REVIEW_WINDOW_DAYS, ChronoUnit.DAYS)
    }

    fun canEditReply(review: Review, now: Instant): Boolean {
        val replyAt = review.masterReplyAt ?: return false
        return !now.isAfter(replyAt.plus(REPLY_EDIT_WINDOW_HOURS, ChronoUnit.HOURS))
    }
}
