package com.qlee.reviews.dto

import jakarta.validation.constraints.Max
import jakarta.validation.constraints.Min

data class CreateReviewDto(
    @field:Min(1)
    @field:Max(5)
    val rating: Int,

    val text: String? = null,
)
