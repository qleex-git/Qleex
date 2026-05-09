package com.qleex.auth.dto

import jakarta.validation.Valid
import jakarta.validation.constraints.NotBlank

data class TelegramAuthDto(
    // Строка initData из Telegram.WebApp.initData
    @field:NotBlank
    val initData: String,

    val deviceId: String? = null,

    /** Optional registration bundle (see [RegistrationDataDto]). */
    @field:Valid
    val registrationData: RegistrationDataDto? = null,
) {
    // Prevent initData from leaking into logs via Kotlin data class toString()
    override fun toString() = "TelegramAuthDto(initData=[REDACTED], deviceId=$deviceId, " +
        "registrationData=${if (registrationData != null) "[present]" else "null"})"
}
