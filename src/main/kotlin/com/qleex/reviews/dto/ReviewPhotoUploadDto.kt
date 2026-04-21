package com.qleex.reviews.dto

import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.Size

data class ReviewPhotoUploadDto(
    // MediaUploadPolicy.validateContentType also enforces the domain check; cap length
    // here so a malformed client cannot flood the validator with a multi-MB string.
    @field:NotBlank
    @field:Size(max = 64)
    val contentType: String,
)

data class ReviewPhotoUploadResult(val uploadUrl: String, val storageKey: String)
