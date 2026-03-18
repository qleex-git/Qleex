package com.qleex.reviews

import com.qleex.common.response.ApiResponse
import com.qleex.reviews.dto.*
import com.qleex.users.entity.User
import jakarta.validation.Valid
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.security.access.prepost.PreAuthorize
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.web.bind.annotation.*
import java.util.UUID

@RestController
class ReviewController(
    private val reviewService: ReviewService,
) {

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
}
