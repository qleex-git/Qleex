package com.qleex.reviews.dto

import com.qleex.reviews.enums.ReviewModerationStatus
import jakarta.validation.constraints.Size

data class ModerateReviewDto(
    val status: ReviewModerationStatus,
    @field:Size(max = 500) val reason: String? = null,
)
