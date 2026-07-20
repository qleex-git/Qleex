package com.qleex.auth.dto

import jakarta.validation.Valid
import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.Size

data class PhoneOtpVerifyDto(
    @field:NotBlank
    val phone: String,

    @field:NotBlank
    val code: String,

    // Bounded: persisted verbatim into refresh_tokens.device_id and adopted on
    // rotation — see RefreshRequestDto for the full rationale.
    @field:Size(max = 128)
    val deviceId: String? = null,

    /**
     * Optional registration bundle — required ONLY on first-time-create
     * (when this verify call would create a fresh `users` row). Returning
     * users may omit; the backend ignores it for them.
     */
    @field:Valid
    val registrationData: RegistrationDataDto? = null,
)
