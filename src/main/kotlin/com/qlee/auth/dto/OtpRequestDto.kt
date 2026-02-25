package com.qlee.auth.dto

import jakarta.validation.constraints.NotBlank

data class OtpRequestDto(
    @field:NotBlank
    val identifier: String,
)
