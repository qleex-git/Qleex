package com.qleex.salons.dto

import com.qleex.reviews.dto.ReviewDto
import java.util.UUID

data class SalonReviewsPageDto(
    val salonId: UUID,
    val avgRating: Double?,
    val reviewCount: Long,
    val reviews: List<ReviewDto>,
    val page: Int,
    val totalPages: Int,
)
