package com.qleex.reviews

import com.qleex.audit.AuditService
import com.qleex.bookings.enums.BookingStatus
import com.qleex.bookings.repository.BookingRepository
import com.qleex.bot.dto.toNotificationData
import com.qleex.common.exception.BusinessRuleException
import com.qleex.common.exception.NotFoundException
import com.qleex.common.outbox.DomainEvent
import com.qleex.common.outbox.OutboxService
import com.qleex.masters.repository.MasterProfileRepository
import com.qleex.reviews.dto.CreateReviewDto
import com.qleex.reviews.dto.CreateReviewReplyDto
import com.qleex.reviews.dto.ReviewDto
import com.qleex.reviews.entity.Review
import com.qleex.reviews.entity.toReplyEventData
import com.qleex.reviews.repository.ReviewRepository
import com.qleex.users.entity.User
import org.springframework.data.domain.PageRequest
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Clock
import java.time.Instant
import java.util.UUID

@Service
class ReviewService(
    private val reviewRepository: ReviewRepository,
    private val bookingRepository: BookingRepository,
    private val masterProfileRepository: MasterProfileRepository,
    private val outboxService: OutboxService,
    private val auditService: AuditService,
    private val clock: Clock,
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

        outboxService.publish(DomainEvent.ReviewCreated(booking.id!!, booking.toNotificationData()))

        return ReviewDto.from(review)
    }

    @Transactional
    fun replyToReview(user: User, reviewId: UUID, dto: CreateReviewReplyDto): ReviewDto {
        val review = reviewRepository.findById(reviewId)
            .orElseThrow { NotFoundException("Review not found") }
        val masterProfile = masterProfileRepository.findByUserId(user.id!!)
            ?: throw NotFoundException("Master profile not found")
        if (review.master.id != masterProfile.id)
            throw NotFoundException("Review not found")
        if (review.masterReply != null)
            throw BusinessRuleException("Reply already exists")

        val replyText = dto.effectiveText
        review.masterReply = replyText
        review.masterReplyAt = Instant.now(clock)
        reviewRepository.save(review)

        outboxService.publish(DomainEvent.ReviewReply(
            aggregateId = review.id!!,
            data = review.toReplyEventData(),
        ))

        auditService.log(
            "REVIEW_REPLY_CREATED", user.id, "REVIEW", review.id.toString(),
            """{"bookingId":"${review.booking.id}"}""",
        )

        return ReviewDto.from(review)
    }

    fun getReviewsForMaster(masterId: UUID): List<ReviewDto> =
        reviewRepository.findAllByMasterIdOrderByCreatedAtDesc(masterId)
            .map { ReviewDto.from(it) }

    fun getReviewsForCurrentMaster(user: User, page: Int, size: Int): List<ReviewDto> {
        val masterProfile = masterProfileRepository.findByUserId(user.id!!)
            ?: throw NotFoundException("Master profile not found")
        val safePage = page.coerceAtLeast(0)
        val safeSize = size.coerceIn(1, 50)
        return reviewRepository.findAllByMasterIdUnrepliedFirst(
            masterProfile.id!!, PageRequest.of(safePage, safeSize),
        ).content.map { ReviewDto.from(it) }
    }

    fun getReviewForBooking(bookingId: UUID): ReviewDto? =
        reviewRepository.findByBookingId(bookingId)?.let { ReviewDto.from(it) }
}
