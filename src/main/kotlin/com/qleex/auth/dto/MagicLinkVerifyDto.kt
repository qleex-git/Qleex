package com.qleex.auth.dto

import jakarta.validation.Valid
import jakarta.validation.constraints.NotBlank

/**
 * `POST /api/v1/auth/email/magic-link/verify` — the SPA posts the [token] it read
 * from the magic-link URL fragment. [registrationData] carries the legal-acceptance
 * bundle for a first-time sign-up (same two-stage flow as email-OTP verify); absent
 * for returning users.
 */
data class MagicLinkVerifyDto(
    @field:NotBlank
    val token: String,

    val deviceId: String? = null,

    @field:Valid
    val registrationData: RegistrationDataDto? = null,
)
