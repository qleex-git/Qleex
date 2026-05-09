package com.qleex.auth.dto

import jakarta.validation.Valid
import jakarta.validation.constraints.NotBlank

data class TelegramLoginVerifyDto(
    @field:NotBlank
    val sessionToken: String,

    @field:NotBlank
    val code: String,

    val deviceId: String? = null,

    /** Optional registration bundle (see [RegistrationDataDto]). */
    @field:Valid
    val registrationData: RegistrationDataDto? = null,
)
