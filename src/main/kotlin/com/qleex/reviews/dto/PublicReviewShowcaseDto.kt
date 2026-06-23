package com.qleex.reviews.dto

import java.time.Instant
import java.util.UUID

/**
 * Platform-wide public testimonial showcase (the marketing /reviews page). APPROVED-only — pre-publish
 * moderation guarantees nothing un-vetted reaches here. Client names are masked ("Анна И.") like
 * top booking platforms; each card links to the real master via [masterSlug].
 */
data class PublicShowcaseReviewDto(
    val id: UUID,
    val clientName: String,
    val rating: Int,
    val text: String,
    val serviceName: String,
    val masterName: String,
    val masterSlug: String?,
    val photos: List<ReviewPhotoDto> = emptyList(),
    val createdAt: Instant,
)

/** Real aggregate trust numbers — replaces the page's former hardcoded "4.9" etc. */
data class PublicReviewStatsDto(
    val averageRating: Double?,
    val totalReviews: Long,
    val mastersCount: Long,
)

data class PublicReviewShowcaseResponseDto(
    val stats: PublicReviewStatsDto,
    val reviews: List<PublicShowcaseReviewDto>,
)
