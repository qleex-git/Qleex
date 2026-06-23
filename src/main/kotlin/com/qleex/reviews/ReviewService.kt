package com.qleex.reviews

import com.qleex.audit.AuditService
import com.qleex.bookings.enums.BookingStatus
import com.qleex.bookings.repository.BookingRepository
import com.qleex.bot.dto.toNotificationData
import com.qleex.common.exception.BusinessRuleException
import com.qleex.common.exception.NotFoundException
import com.qleex.common.outbox.DomainEvent
import com.qleex.common.outbox.OutboxService
import com.qleex.masters.entity.MasterProfile
import com.qleex.masters.repository.MasterProfileRepository
import com.qleex.reviews.dto.CreateReviewDto
import com.qleex.reviews.dto.CreateReviewReplyDto
import com.qleex.reviews.dto.ModerateReviewDto
import com.qleex.reviews.dto.PagedReviewsDto
import com.qleex.reviews.dto.PublicReviewShowcaseResponseDto
import com.qleex.reviews.dto.PublicReviewStatsDto
import com.qleex.reviews.dto.PublicShowcaseReviewDto
import com.qleex.reviews.dto.RatingCount
import com.qleex.reviews.dto.ReviewDto
import com.qleex.reviews.dto.ReviewFiltersDto
import com.qleex.reviews.dto.ReviewPhotoDto
import com.qleex.reviews.dto.ReviewSort
import com.qleex.reviews.dto.ReviewSummaryDto
import com.qleex.reviews.entity.Review
import com.qleex.reviews.entity.ReviewPhoto
import com.qleex.reviews.entity.toReplyEventData
import com.qleex.reviews.enums.ReviewModerationStatus
import com.qleex.reviews.repository.ReviewPhotoRepository
import com.qleex.reviews.repository.ReviewRepository
import com.qleex.storage.MediaUploadPolicy
import com.qleex.storage.StorageService
import com.qleex.users.entity.User
import org.springframework.data.domain.Page
import org.springframework.data.domain.PageRequest
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Clock
import java.time.Instant
import java.util.UUID

@Service
class ReviewService(
    private val reviewRepository: ReviewRepository,
    private val reviewPhotoRepository: ReviewPhotoRepository,
    private val bookingRepository: BookingRepository,
    private val masterProfileRepository: MasterProfileRepository,
    private val outboxService: OutboxService,
    private val auditService: AuditService,
    private val storageService: StorageService,
    private val objectMapper: tools.jackson.databind.ObjectMapper,
    private val clock: Clock,
    // Trailing default keeps existing positional test construction working (OFF = legacy auto-publish);
    // Spring injects the real flag bean. Pre-publish review moderation (#3).
    private val reviewModeration: ReviewModerationFeatureFlag = ReviewModerationFeatureFlag(ReviewModerationProperties()),
) {

    companion object {
        const val MAX_REVIEW_PHOTOS = 5
    }

    @Transactional
    fun createReview(user: User, bookingId: UUID, dto: CreateReviewDto): ReviewDto {
        val booking = bookingRepository.findById(bookingId)
            .orElseThrow { NotFoundException("Запись не найдена") }

        if (booking.client.id != user.id) {
            throw NotFoundException("Запись не найдена")
        }

        val hasReview = reviewRepository.existsByBookingId(bookingId)
        if (!ReviewPolicy.canCreate(booking, hasReview, Instant.now(clock))) {
            throw BusinessRuleException(
                when {
                    booking.status != BookingStatus.COMPLETED -> "Можно оставить отзыв только на завершённую запись"
                    hasReview -> "Отзыв уже существует"
                    else -> "Время для отзыва истекло"
                }
            )
        }

        val keys = dto.photoStorageKeys.orEmpty()
        if (keys.size > MAX_REVIEW_PHOTOS) {
            throw BusinessRuleException("Максимум $MAX_REVIEW_PHOTOS фото на отзыв")
        }

        // F27: TOCTOU on `existsByBookingId` — two concurrent submissions both
        // pass the guard and both reach `save`. The second hits the
        // `reviews_booking_id_key` UNIQUE constraint and surfaces a 500. Map the
        // DB-side rejection to the same user-friendly BusinessRuleException
        // emitted by ReviewPolicy.canCreate above.
        val review = try {
            reviewRepository.save(
                Review(
                    booking = booking,
                    client = user,
                    master = booking.master,
                    rating = dto.rating,
                    text = dto.text,
                    // Pre-publish moderation (#3): PENDING_REVIEW when the flag is ON, else APPROVED
                    // (legacy auto-publish). Public listing + rating cache hard-require APPROVED.
                    moderationStatus = if (reviewModeration.isEnabled) {
                        ReviewModerationStatus.PENDING_REVIEW
                    } else {
                        ReviewModerationStatus.APPROVED
                    },
                )
            )
        } catch (e: org.springframework.dao.DataIntegrityViolationException) {
            throw BusinessRuleException("Отзыв уже существует")
        }

        val photoDtos = if (keys.isNotEmpty()) {
            keys.forEachIndexed { index, key ->
                MediaUploadPolicy.validateKeyOwnership(key, user.id!!)
                if (!storageService.verifyObjectExists(key)) {
                    throw BusinessRuleException("Фото не найдено в хранилище: $key")
                }
            }
            val photos = keys.mapIndexed { index, key ->
                ReviewPhoto(
                    review = review,
                    photoUrl = storageService.getPublicUrl(key),
                    storageKey = key,
                    sortOrder = index,
                )
            }
            reviewPhotoRepository.saveAll(photos).map { ReviewPhotoDto.from(it) }
        } else {
            emptyList()
        }

        // B-BE-H2: refresh the denormalized rating cache on master_profiles. avg_rating AND
        // review_count are computed APPROVED-only (refreshRatingCache WHERE moderation_status='APPROVED'),
        // so an auto-published (APPROVED) review moves them now; a PENDING one (pre-moderation flag ON)
        // leaves them untouched until an admin approves it and the cache is refreshed again.
        refreshMasterRatingCache(booking.master)

        outboxService.publish(DomainEvent.ReviewCreated(booking.id!!, booking.toNotificationData()))

        return ReviewDto.from(review, photos = photoDtos)
    }

    @Transactional
    fun replyToReview(user: User, reviewId: UUID, dto: CreateReviewReplyDto): ReviewDto {
        val review = reviewRepository.findById(reviewId)
            .orElseThrow { NotFoundException("Отзыв не найден") }
        val masterProfile = masterProfileRepository.findByUserId(user.id!!)
            ?: throw NotFoundException("Профиль мастера не найден")
        if (review.master.id != masterProfile.id)
            throw NotFoundException("Отзыв не найден")
        if (review.masterReply != null)
            throw BusinessRuleException("Ответ уже существует")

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
            objectMapper.writeValueAsString(mapOf("bookingId" to review.booking.id)),
        )

        return ReviewDto.from(review, includeModerationStatus = true)
    }

    @Transactional
    fun editReply(user: User, reviewId: UUID, dto: CreateReviewReplyDto): ReviewDto {
        val review = reviewRepository.findById(reviewId)
            .orElseThrow { NotFoundException("Отзыв не найден") }
        val masterProfile = masterProfileRepository.findByUserId(user.id!!)
            ?: throw NotFoundException("Профиль мастера не найден")
        if (review.master.id != masterProfile.id)
            throw NotFoundException("Отзыв не найден")
        if (review.masterReply == null)
            throw BusinessRuleException("Нет ответа для редактирования")

        if (!ReviewPolicy.canEditReply(review, Instant.now(clock))) {
            throw BusinessRuleException("Время редактирования истекло (24ч)")
        }

        review.masterReply = dto.effectiveText
        review.masterReplyEditedAt = Instant.now(clock)
        // masterReplyAt НЕ мутируется — original timestamp preserved
        reviewRepository.save(review)

        auditService.log("REVIEW_REPLY_EDITED", user.id, "REVIEW", review.id.toString())

        return ReviewDto.from(review, includeModerationStatus = true)
    }

    fun getReviewsForMaster(masterId: UUID): List<ReviewDto> {
        val reviews = reviewRepository.findAllByMasterIdOrderByCreatedAtDesc(masterId)
            .filter { it.moderationStatus == ReviewModerationStatus.APPROVED }
        return withPhotos(reviews)
    }

    /**
     * Platform-wide testimonial showcase for the public marketing /reviews page. APPROVED-only,
     * names masked. Real aggregate stats replace the page's former hardcoded figures.
     */
    @Transactional(readOnly = true)
    fun getPublicShowcase(limit: Int): PublicReviewShowcaseResponseDto {
        val safeLimit = limit.coerceIn(1, 30)
        val reviews = reviewRepository.findApprovedShowcase(PageRequest.of(0, safeLimit))
        val photosByReview = reviews.mapNotNull { it.id }
            .takeIf { it.isNotEmpty() }
            ?.let { reviewPhotoRepository.findAllByReviewIdIn(it).groupBy { p -> p.review.id!! } }
            ?: emptyMap()

        val cards = reviews.map { r ->
            PublicShowcaseReviewDto(
                id = r.id!!,
                clientName = maskClientName(r.client.name),
                rating = r.rating,
                text = r.text!!,
                serviceName = r.booking.service.name,
                masterName = r.master.displayName,
                masterSlug = r.master.slug,
                photos = photosByReview[r.id]?.map { ReviewPhotoDto.from(it) } ?: emptyList(),
                createdAt = r.createdAt,
            )
        }

        val stats = PublicReviewStatsDto(
            averageRating = reviewRepository.averageApprovedRating()?.let { Math.round(it * 10) / 10.0 },
            totalReviews = reviewRepository.countApprovedShowcase(),
            mastersCount = reviewRepository.countDistinctMastersWithApproved(),
        )
        return PublicReviewShowcaseResponseDto(stats = stats, reviews = cards)
    }

    /** "Анна Иванова" → "Анна И."; single name kept as-is; blank/null → "Гость". */
    private fun maskClientName(name: String?): String {
        val parts = name?.trim().orEmpty().split(Regex("\\s+")).filter { it.isNotEmpty() }
        return when {
            parts.isEmpty() -> "Гость"
            parts.size == 1 -> parts[0]
            else -> "${parts[0]} ${parts[1].first().uppercaseChar()}."
        }
    }

    fun getReviewsForCurrentMaster(user: User, page: Int, size: Int): List<ReviewDto> {
        val masterProfile = masterProfileRepository.findByUserId(user.id!!)
            ?: throw NotFoundException("Профиль мастера не найден")
        val safePage = page.coerceAtLeast(0)
        val safeSize = size.coerceIn(1, 50)
        val reviews = reviewRepository.findAllByMasterIdUnrepliedFirst(
            masterProfile.id!!, PageRequest.of(safePage, safeSize),
        ).content
        return withPhotos(reviews, includeModerationStatus = true)
    }

    fun getReviewForBooking(bookingId: UUID): ReviewDto? {
        val review = reviewRepository.findByBookingId(bookingId) ?: return null
        val photos = reviewPhotoRepository.findByReviewIdOrderBySortOrder(review.id!!)
            .map { ReviewPhotoDto.from(it) }
        return ReviewDto.from(review, photos = photos)
    }

    // --- Paginated public reviews ---

    fun getReviewsForMasterPaginated(
        masterId: UUID,
        page: Int,
        size: Int,
        minRating: Int?,
        withTextOnly: Boolean,
        sort: ReviewSort,
    ): PagedReviewsDto {
        val safePage = page.coerceAtLeast(0)
        val safeSize = size.coerceIn(1, 50)
        val pageable = PageRequest.of(safePage, safeSize)

        val reviewPage: Page<Review> = when (sort) {
            ReviewSort.NEWEST -> reviewRepository.findPublicReviewsNewest(masterId, minRating, withTextOnly, pageable)
            ReviewSort.OLDEST -> reviewRepository.findPublicReviewsOldest(masterId, minRating, withTextOnly, pageable)
            ReviewSort.HIGHEST -> reviewRepository.findPublicReviewsHighest(masterId, minRating, withTextOnly, pageable)
            ReviewSort.LOWEST -> reviewRepository.findPublicReviewsLowest(masterId, minRating, withTextOnly, pageable)
        }

        return PagedReviewsDto(
            reviews = withPhotos(reviewPage.content),
            page = safePage,
            size = safeSize,
            totalCount = reviewPage.totalElements,
            totalPages = reviewPage.totalPages,
            hasNext = reviewPage.hasNext(),
            hasPrevious = reviewPage.hasPrevious(),
            sort = sort.name,
            filters = ReviewFiltersDto(minRating = minRating, withTextOnly = withTextOnly),
        )
    }

    fun getReviewSummary(masterId: UUID): ReviewSummaryDto {
        val totalCount = reviewRepository.countApprovedByMasterId(masterId)
        if (totalCount == 0L) {
            return ReviewSummaryDto(
                averageRating = null,
                totalCount = 0,
                distribution = (1..5).map { RatingCount(it, 0) },
                replyRate = null,
                withTextCount = 0,
            )
        }

        val avgRating = reviewRepository.averageRatingByMasterId(masterId)
        val distribution = reviewRepository.ratingDistribution(masterId)
        val repliedCount = reviewRepository.countApprovedWithReply(masterId)
        val withTextCount = reviewRepository.countApprovedWithText(masterId)

        // Fill in missing ratings with 0 count
        val distributionMap = distribution.associate { it.getRating() to it.getCount() }
        val fullDistribution = (1..5).map { RatingCount(it, distributionMap[it] ?: 0) }

        return ReviewSummaryDto(
            averageRating = avgRating?.let { Math.round(it * 10.0) / 10.0 },
            totalCount = totalCount,
            distribution = fullDistribution,
            replyRate = repliedCount.toDouble() / totalCount,
            withTextCount = withTextCount,
        )
    }

    // --- Admin moderation ---

    @Transactional
    fun moderateReview(reviewId: UUID, dto: ModerateReviewDto, actor: User) {
        val review = reviewRepository.findById(reviewId)
            .orElseThrow { NotFoundException("Отзыв не найден") }

        if (dto.status == ReviewModerationStatus.REJECTED) {
            val reason = dto.reason?.trim()
            if (reason.isNullOrEmpty() || reason.length < 5) {
                throw BusinessRuleException("Причина обязательна для отклонения (мин. 5 символов)")
            }
            review.moderationReason = reason
        } else {
            review.moderationReason = null
        }

        review.moderationStatus = dto.status
        review.moderatedBy = actor.id
        review.moderatedAt = Instant.now(clock)
        reviewRepository.save(review)

        // B-BE-H2: status flip changes APPROVED-only avg; recompute and cache.
        refreshMasterRatingCache(review.master)

        auditService.log(
            "REVIEW_MODERATED", actor.id, "REVIEW", review.id.toString(),
            objectMapper.writeValueAsString(mapOf("status" to dto.status, "masterId" to review.master.id)),
        )
    }

    /**
     * B-BE-H2 / F30 / B1 — refresh denormalized rating cache on master_profiles
     * via a native SQL UPDATE that bypasses @Version optimistic-lock contention.
     *
     * Why not entity manipulation: two concurrent reviewers on the same master
     * both load `booking.master` at the same `version`, both compute new
     * avg/count, both call `save()`. The loser hits OptimisticLockException →
     * 500 + the review save rolls back. The SQL UPDATE is atomic and leaves
     * the @Version row untouched, so reviews never collide on this path.
     *
     * Called inside the same @Transactional as the review change so the cache
     * is consistent with query results at every commit boundary.
     */
    private fun refreshMasterRatingCache(master: MasterProfile) {
        val masterId = requireNotNull(master.id) {
            "MasterProfile must be persisted before rating-cache refresh"
        }
        masterProfileRepository.refreshRatingCache(masterId)
    }

    fun getReviewsForAdmin(
        status: ReviewModerationStatus?,
        page: Int,
        size: Int,
    ): Page<Review> {
        val safePage = page.coerceAtLeast(0)
        val safeSize = size.coerceIn(1, 50)
        val pageable = PageRequest.of(safePage, safeSize)

        return if (status != null) {
            reviewRepository.findByModerationStatus(status, pageable)
        } else {
            reviewRepository.findAll(pageable)
        }
    }

    @Transactional
    fun deleteReviewPhoto(actor: User, reviewId: UUID, photoId: UUID) {
        val photo = reviewPhotoRepository.findByIdAndReviewId(photoId, reviewId)
            ?: throw NotFoundException("Фото не найдено")
        runCatching { storageService.deleteObject(photo.storageKey) }
        reviewPhotoRepository.delete(photo)
        auditService.log(
            "REVIEW_PHOTO_DELETED", actor.id, "REVIEW", reviewId.toString(),
            objectMapper.writeValueAsString(mapOf("photoId" to photoId)),
        )
    }

    // --- Internal helpers ---

    private fun withPhotos(
        reviews: List<Review>,
        includeModerationStatus: Boolean = false,
    ): List<ReviewDto> {
        if (reviews.isEmpty()) return emptyList()
        val reviewIds = reviews.mapNotNull { it.id }
        val photosByReviewId = if (reviewIds.isNotEmpty()) {
            reviewPhotoRepository.findAllByReviewIdIn(reviewIds)
                .groupBy { it.review.id!! }
        } else {
            emptyMap()
        }
        return reviews.map { review ->
            val photos = photosByReviewId[review.id]
                ?.sortedBy { it.sortOrder }
                ?.map { ReviewPhotoDto.from(it) } ?: emptyList()
            ReviewDto.from(review, includeModerationStatus = includeModerationStatus, photos = photos)
        }
    }
}
