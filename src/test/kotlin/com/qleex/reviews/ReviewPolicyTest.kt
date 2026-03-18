package com.qleex.reviews

import com.qleex.bookings.entity.Booking
import com.qleex.bookings.enums.BookingStatus
import com.qleex.masters.entity.MasterProfile
import com.qleex.masters.entity.MasterService
import com.qleex.reviews.entity.Review
import com.qleex.testUser
import com.qleex.users.enums.Role
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID

class ReviewPolicyTest {

    private val clientUser = testUser(id = UUID.fromString("00000000-0000-0000-0000-000000000001"), role = Role.CLIENT)
    private val masterUser = testUser(id = UUID.fromString("00000000-0000-0000-0000-000000000002"), role = Role.MASTER)

    private fun setId(entity: Any, id: UUID) {
        val field = entity.javaClass.getDeclaredField("id")
        field.isAccessible = true
        field.set(entity, id)
    }

    private fun testBooking(
        status: BookingStatus = BookingStatus.COMPLETED,
        completedAt: Instant? = Instant.parse("2025-06-01T12:00:00Z"),
    ): Booking {
        val master = MasterProfile(user = masterUser, displayName = "Master", city = "Moscow")
        setId(master, UUID.fromString("00000000-0000-0000-0000-000000000010"))
        val service = MasterService(master = master, name = "Haircut", priceKopecks = 200000, durationMinutes = 60)
        setId(service, UUID.fromString("00000000-0000-0000-0000-000000000020"))
        val booking = Booking(
            client = clientUser,
            master = master,
            service = service,
            startsAt = Instant.parse("2025-06-01T10:00:00Z"),
            endsAt = Instant.parse("2025-06-01T11:00:00Z"),
            status = status,
        )
        booking.completedAt = completedAt
        setId(booking, UUID.fromString("00000000-0000-0000-0000-000000000040"))
        return booking
    }

    private fun testReview(replyAt: Instant? = null): Review {
        val booking = testBooking()
        val review = Review(
            booking = booking,
            client = clientUser,
            master = booking.master,
            rating = 5,
            text = "Great",
        )
        if (replyAt != null) {
            review.masterReply = "Thanks"
            review.masterReplyAt = replyAt
        }
        setId(review, UUID.fromString("00000000-0000-0000-0000-000000000050"))
        return review
    }

    // --- canCreate ---

    @Test
    fun `canCreate returns true within window`() {
        val booking = testBooking(completedAt = Instant.parse("2025-06-01T12:00:00Z"))
        val now = Instant.parse("2025-06-15T12:00:00Z") // 14 days later

        assertTrue(ReviewPolicy.canCreate(booking, hasReview = false, now = now))
    }

    @Test
    fun `canCreate returns true at exact 30 day boundary`() {
        val completedAt = Instant.parse("2025-06-01T12:00:00Z")
        val now = completedAt.plus(30, ChronoUnit.DAYS)
        val booking = testBooking(completedAt = completedAt)

        assertTrue(ReviewPolicy.canCreate(booking, hasReview = false, now = now))
    }

    @Test
    fun `canCreate returns false after 30 day window`() {
        val completedAt = Instant.parse("2025-06-01T12:00:00Z")
        val now = completedAt.plus(30, ChronoUnit.DAYS).plusSeconds(1)
        val booking = testBooking(completedAt = completedAt)

        assertFalse(ReviewPolicy.canCreate(booking, hasReview = false, now = now))
    }

    @Test
    fun `canCreate returns false when not COMPLETED`() {
        val booking = testBooking(status = BookingStatus.CONFIRMED)

        assertFalse(ReviewPolicy.canCreate(booking, hasReview = false, now = Instant.now()))
    }

    @Test
    fun `canCreate returns false when has review`() {
        val booking = testBooking()

        assertFalse(ReviewPolicy.canCreate(booking, hasReview = true, now = Instant.now()))
    }

    @Test
    fun `canCreate returns false when completedAt is null`() {
        val booking = testBooking(completedAt = null)

        assertFalse(ReviewPolicy.canCreate(booking, hasReview = false, now = Instant.now()))
    }

    // --- reviewDeadline ---

    @Test
    fun `reviewDeadline returns completedAt plus 30 days`() {
        val completedAt = Instant.parse("2025-06-01T12:00:00Z")
        val booking = testBooking(completedAt = completedAt)

        assertEquals(completedAt.plus(30, ChronoUnit.DAYS), ReviewPolicy.reviewDeadline(booking))
    }

    @Test
    fun `reviewDeadline returns null when completedAt is null`() {
        val booking = testBooking(completedAt = null)

        assertNull(ReviewPolicy.reviewDeadline(booking))
    }

    // --- canEditReply ---

    @Test
    fun `canEditReply returns true within 24h`() {
        val replyAt = Instant.parse("2025-06-01T12:00:00Z")
        val review = testReview(replyAt = replyAt)
        val now = replyAt.plus(23, ChronoUnit.HOURS)

        assertTrue(ReviewPolicy.canEditReply(review, now))
    }

    @Test
    fun `canEditReply returns true at exact 24h boundary`() {
        val replyAt = Instant.parse("2025-06-01T12:00:00Z")
        val review = testReview(replyAt = replyAt)
        val now = replyAt.plus(24, ChronoUnit.HOURS)

        assertTrue(ReviewPolicy.canEditReply(review, now))
    }

    @Test
    fun `canEditReply returns false after 24h`() {
        val replyAt = Instant.parse("2025-06-01T12:00:00Z")
        val review = testReview(replyAt = replyAt)
        val now = replyAt.plus(24, ChronoUnit.HOURS).plusSeconds(1)

        assertFalse(ReviewPolicy.canEditReply(review, now))
    }

    @Test
    fun `canEditReply returns false when no reply`() {
        val review = testReview(replyAt = null)

        assertFalse(ReviewPolicy.canEditReply(review, Instant.now()))
    }
}
