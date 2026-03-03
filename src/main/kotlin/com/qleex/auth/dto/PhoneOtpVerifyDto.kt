package com.qleex.auth.dto

import jakarta.validation.constraints.NotBlank

data class PhoneOtpVerifyDto(
    @field:NotBlank
    val phone: String,

    @field:NotBlank
    val code: String,

    val deviceId: String? = null,
)
