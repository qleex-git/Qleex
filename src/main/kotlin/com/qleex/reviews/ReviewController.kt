package com.qleex.reviews

import com.qleex.bot.MasterReviewRequestService
import com.qleex.common.response.ApiResponse
import com.qleex.reviews.dto.CreateReviewDto
import com.qleex.reviews.dto.CreateReviewReplyDto
import com.qleex.reviews.dto.PagedReviewsDto
import com.qleex.reviews.dto.PublicReviewShowcaseResponseDto
import com.qleex.reviews.dto.ReviewDto
import com.qleex.reviews.dto.ReviewPhotoUploadDto
import com.qleex.reviews.dto.ReviewPhotoUploadResult
import com.qleex.reviews.dto.ReviewRequestResultDto
import com.qleex.reviews.dto.ReviewSort
import com.qleex.reviews.dto.ReviewSummaryDto
import com.qleex.storage.MediaUploadPolicy
import com.qleex.storage.StorageService
import com.qleex.users.entity.User
import jakarta.validation.Valid
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.security.access.prepost.PreAuthorize
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.PutMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController
import java.util.UUID

@RestController
class ReviewController(
    private val reviewService: ReviewService,
    private val storageService: StorageService,
    private val masterReviewRequestService: MasterReviewRequestService,
) {

    /** Master taps "Запросить отзыв" on a completed booking — fires the review prompt on demand. */
    @PostMapping("/api/v1/app/masters/me/bookings/{bookingId}/review-request")
    @PreAuthorize("hasRole('MASTER')")
    fun requestReview(
        @AuthenticationPrincipal user: User,
        @PathVariable bookingId: UUID,
    ): ResponseEntity<ApiResponse<ReviewRequestResultDto>> =
        ResponseEntity.ok(ApiResponse.success(masterReviewRequestService.requestReview(user, bookingId)))

    @PostMapping("/api/v1/app/bookings/{bookingId}/review")
    @PreAuthorize("hasRole('CLIENT')")
    fun createReview(
        @AuthenticationPrincipal user: User,
        @PathVariable bookingId: UUID,
        @Valid @RequestBody dto: CreateReviewDto,
    ): ResponseEntity<ApiResponse<ReviewDto>> =
        ResponseEntity.status(HttpStatus.CREATED)
            .body(ApiResponse.success(reviewService.createReview(user, bookingId, dto)))

    @GetMapping("/api/v1/public/masters/{masterId}/reviews")
    fun getReviewsForMaster(
        @PathVariable masterId: UUID,
        @RequestParam(defaultValue = "0") page: Int,
        @RequestParam(defaultValue = "20") size: Int,
        @RequestParam(defaultValue = "NEWEST") sort: ReviewSort,
        @RequestParam(required = false) minRating: Int?,
        @RequestParam(defaultValue = "false") withTextOnly: Boolean,
    ): ResponseEntity<ApiResponse<PagedReviewsDto>> =
        ResponseEntity.ok(ApiResponse.success(
            reviewService.getReviewsForMasterPaginated(masterId, page, size, minRating, withTextOnly, sort)
        ))

    @GetMapping("/api/v1/public/masters/{masterId}/reviews/summary")
    fun getReviewSummary(
        @PathVariable masterId: UUID,
    ): ResponseEntity<ApiResponse<ReviewSummaryDto>> =
        ResponseEntity.ok(ApiResponse.success(reviewService.getReviewSummary(masterId)))

    /** Platform-wide testimonial showcase + real trust stats for the public marketing /reviews page. */
    @GetMapping("/api/v1/public/reviews/showcase")
    fun getPublicShowcase(
        @RequestParam(defaultValue = "12") limit: Int,
    ): ResponseEntity<ApiResponse<PublicReviewShowcaseResponseDto>> =
        ResponseEntity.ok(ApiResponse.success(reviewService.getPublicShowcase(limit)))

    @PostMapping("/api/v1/app/masters/me/reviews/{reviewId}/reply")
    @PreAuthorize("hasRole('MASTER')")
    fun replyToReview(
        @AuthenticationPrincipal user: User,
        @PathVariable reviewId: UUID,
        @Valid @RequestBody dto: CreateReviewReplyDto,
    ): ResponseEntity<ApiResponse<ReviewDto>> =
        ResponseEntity.ok(ApiResponse.success(reviewService.replyToReview(user, reviewId, dto)))

    @PutMapping("/api/v1/app/masters/me/reviews/{reviewId}/reply")
    @PreAuthorize("hasRole('MASTER')")
    fun editReply(
        @AuthenticationPrincipal user: User,
        @PathVariable reviewId: UUID,
        @Valid @RequestBody dto: CreateReviewReplyDto,
    ): ResponseEntity<ApiResponse<ReviewDto>> =
        ResponseEntity.ok(ApiResponse.success(reviewService.editReply(user, reviewId, dto)))

    @GetMapping("/api/v1/app/masters/me/reviews")
    @PreAuthorize("hasRole('MASTER')")
    fun getMyReviews(
        @AuthenticationPrincipal user: User,
        @RequestParam(defaultValue = "0") page: Int,
        @RequestParam(defaultValue = "20") size: Int,
    ): ResponseEntity<ApiResponse<List<ReviewDto>>> =
        ResponseEntity.ok(ApiResponse.success(reviewService.getReviewsForCurrentMaster(user, page, size)))

    @PostMapping("/api/v1/app/reviews/upload-url")
    @PreAuthorize("hasRole('CLIENT')")
    fun getUploadUrl(
        @AuthenticationPrincipal user: User,
        @Valid @RequestBody dto: ReviewPhotoUploadDto,
    ): ResponseEntity<ApiResponse<ReviewPhotoUploadResult>> {
        MediaUploadPolicy.validateContentType(dto.contentType)
        val ext = MediaUploadPolicy.extensionFromContentType(dto.contentType)
        val key = MediaUploadPolicy.generateKey("review-photos", user.id!!, ext)
        val url = storageService.generatePresignedUploadUrl(key, dto.contentType, MediaUploadPolicy.MAX_FILE_SIZE)
        return ResponseEntity.ok(ApiResponse.success(ReviewPhotoUploadResult(uploadUrl = url, storageKey = key)))
    }
}
