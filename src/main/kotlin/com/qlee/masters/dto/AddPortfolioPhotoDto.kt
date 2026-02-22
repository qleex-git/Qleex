package com.qlee.masters.dto

import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.Size

data class AddPortfolioPhotoDto(
    @field:NotBlank @field:Size(max = 2048) val url: String,
    val sortOrder: Int = 0,
)
