package com.qleex.storage.dto

import jakarta.validation.constraints.Min
import jakarta.validation.constraints.NotBlank

data class PresignedUrlRequestDto(
    @field:NotBlank
    val contentType: String,
    @field:Min(1)
    val fileSize: Long,
    /** Object namespace: "portfolio" (default) or "chat". Maps to an S3 key-prefix allowlist. */
    val purpose: String? = null,
)
