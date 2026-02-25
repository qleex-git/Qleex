package com.qlee.auth.dto

import jakarta.validation.constraints.NotBlank

data class OtpVerifyDto(
    @field:NotBlank
    val identifier: String,

    @field:NotBlank
    val code: String,

    val deviceId: String? = null,
)
