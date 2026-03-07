package com.qleex.reviews

import com.qleex.bookings.enums.BookingStatus
import com.qleex.bookings.repository.BookingRepository
import com.qleex.common.exception.BusinessRuleException
import com.qleex.common.exception.NotFoundException
import com.qleex.reviews.dto.CreateReviewDto
import com.qleex.reviews.dto.ReviewDto
import com.qleex.reviews.entity.Review
import com.qleex.reviews.repository.ReviewRepository
import com.qleex.users.entity.User
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.util.UUID

@Service
class ReviewService(
    private val reviewRepository: ReviewRepository,
    private val bookingRepository: BookingRepository,
) {

    @Transactional
    fun createReview(user: User, bookingId: UUID, dto: CreateReviewDto): ReviewDto {
        val booking = bookingRepository.findById(bookingId)
            .orElseThrow { NotFoundException("Booking not found") }

        if (booking.client.id != user.id) {
            throw NotFoundException("Booking not found")
        }

        if (booking.status != BookingStatus.COMPLETED) {
            throw BusinessRuleException("Can only review completed bookings")
        }

        // One review per booking: app-level check provides friendly validation error message.
        // DB unique constraint on reviews.booking_id (V9) is the final enforcement against
        // concurrent duplicate submissions.
        if (reviewRepository.existsByBookingId(bookingId)) {
            throw BusinessRuleException("Review already exists")
        }

        val review = reviewRepository.save(
            Review(
                booking = booking,
                client = user,
                master = booking.master,
                rating = dto.rating,
                text = dto.text,
            )
        )
        return ReviewDto.from(review)
    }

    fun getReviewsForMaster(masterId: UUID): List<ReviewDto> =
        reviewRepository.findAllByMasterIdOrderByCreatedAtDesc(masterId)
            .map { ReviewDto.from(it) }

    fun getReviewForBooking(bookingId: UUID): ReviewDto? =
        reviewRepository.findByBookingId(bookingId)?.let { ReviewDto.from(it) }
}
