package com.qleex.auth.dto

import jakarta.validation.Valid
import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.Size

/**
 * `POST /api/v1/auth/email/magic-link/verify` — the SPA posts the [token] it read
 * from the magic-link URL fragment. [registrationData] carries the legal-acceptance
 * bundle for a first-time sign-up (same two-stage flow as email-OTP verify); absent
 * for returning users.
 */
data class MagicLinkVerifyDto(
    // A genuine token is exactly 43 chars (32 bytes base64url, no padding); 128 gives
    // headroom for any future format change while bounding the work an attacker can
    // force — without it, megabyte-scale junk would reach SHA-256 + the DB lookup
    // before the guaranteed 401.
    @field:NotBlank
    @field:Size(max = 128)
    val token: String,

    @field:Size(max = 256)
    // Bounded: persisted verbatim into refresh_tokens.device_id and adopted on
    // rotation — see RefreshRequestDto for the full rationale.
    @field:Size(max = 128)
    val deviceId: String? = null,

    @field:Valid
    val registrationData: RegistrationDataDto? = null,
)
