package com.qleex.auth.dto

import jakarta.validation.constraints.NotBlank

data class OAuthLoginDto(
    @field:NotBlank
    val idToken: String,

    val deviceId: String? = null,
)
