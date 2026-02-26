package com.qlee.auth.dto

import jakarta.validation.constraints.NotBlank

data class PhoneOtpRequestDto(
    @field:NotBlank
    val phone: String,
)
