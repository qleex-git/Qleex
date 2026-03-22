package com.qleex.reviews.dto

import jakarta.validation.constraints.Max
import jakarta.validation.constraints.Min
import jakarta.validation.constraints.Size

data class CreateReviewDto(
    @field:Min(1)
    @field:Max(5)
    val rating: Int,

    @field:Size(max = 2000)
    val text: String? = null,

    @field:Size(max = 5)
    val photoStorageKeys: List<String>? = null,
)
