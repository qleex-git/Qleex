package com.qlee.auth.dto

data class TokenResponseDto(
    val accessToken: String,
    val refreshToken: String,
    val tokenType: String = "Bearer",
    val isNewUser: Boolean = false,
)
