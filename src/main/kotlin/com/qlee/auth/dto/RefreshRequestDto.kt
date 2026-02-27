package com.qlee.auth.dto

import jakarta.validation.constraints.NotBlank

data class RefreshRequestDto(
    @field:NotBlank
    val refreshToken: String,
    val deviceId: String? = null,
)
