package com.qleex.auth.dto

import jakarta.validation.Valid
import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.Size

data class TelegramAuthDto(
    // Строка initData из Telegram.WebApp.initData
    @field:NotBlank
    val initData: String,

    // Bounded: persisted verbatim into refresh_tokens.device_id and adopted on
    // rotation — see RefreshRequestDto for the full rationale.
    @field:Size(max = 128)
    val deviceId: String? = null,

    /** Optional registration bundle (see [RegistrationDataDto]). */
    @field:Valid
    val registrationData: RegistrationDataDto? = null,
) {
    // Prevent initData from leaking into logs via Kotlin data class toString()
    override fun toString() = "TelegramAuthDto(initData=[REDACTED], deviceId=$deviceId, " +
        "registrationData=${if (registrationData != null) "[present]" else "null"})"
}
