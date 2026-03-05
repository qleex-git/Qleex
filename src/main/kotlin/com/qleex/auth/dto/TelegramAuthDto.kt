package com.qleex.auth.dto

import jakarta.validation.constraints.NotBlank

data class TelegramAuthDto(
    // Строка initData из Telegram.WebApp.initData
    @field:NotBlank
    val initData: String,

    val deviceId: String? = null,
) {
    // Prevent initData from leaking into logs via Kotlin data class toString()
    override fun toString() = "TelegramAuthDto(initData=[REDACTED], deviceId=$deviceId)"
}
