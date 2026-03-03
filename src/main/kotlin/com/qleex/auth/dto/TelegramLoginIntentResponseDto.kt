package com.qleex.auth.dto

data class TelegramLoginIntentResponseDto(
    val sessionToken: String,
    val deepLink: String,
    val expiresInSeconds: Long,
)
