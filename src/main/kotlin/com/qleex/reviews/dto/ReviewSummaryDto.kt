package com.qleex.reviews.dto

data class ReviewSummaryDto(
    val averageRating: Double?,
    val totalCount: Long,
    val distribution: List<RatingCount>,
    val replyRate: Double?,
    val withTextCount: Long,
)
