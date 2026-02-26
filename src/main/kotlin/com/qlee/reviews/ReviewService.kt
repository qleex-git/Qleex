package com.qlee.reviews

import com.qlee.bookings.enums.BookingStatus
import com.qlee.bookings.repository.BookingRepository
import com.qlee.common.exception.BusinessRuleException
import com.qlee.common.exception.NotFoundException
import com.qlee.reviews.dto.CreateReviewDto
import com.qlee.reviews.dto.ReviewDto
import com.qlee.reviews.entity.Review
import com.qlee.reviews.repository.ReviewRepository
import com.qlee.users.entity.User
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
