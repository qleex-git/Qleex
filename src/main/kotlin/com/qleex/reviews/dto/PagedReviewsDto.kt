package com.qleex.reviews.dto

data class RatingCount(val rating: Int, val count: Long)

data class ReviewFiltersDto(
    val minRating: Int?,
    val withTextOnly: Boolean,
)

data class PagedReviewsDto(
    val reviews: List<ReviewDto>,
    val page: Int,
    val size: Int,
    val totalCount: Long,
    val totalPages: Int,
    val hasNext: Boolean,
    val hasPrevious: Boolean,
    val sort: String,
    val filters: ReviewFiltersDto,
)
