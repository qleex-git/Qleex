package com.qleex.reviews

import com.qleex.common.response.ApiResponse
import com.qleex.reviews.dto.CreateReviewDto
import com.qleex.reviews.dto.ReviewDto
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
    ): ResponseEntity<ApiResponse<List<ReviewDto>>> =
        ResponseEntity.ok(ApiResponse.success(reviewService.getReviewsForMaster(masterId)))
}
