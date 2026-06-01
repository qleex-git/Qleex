package com.qleex.auth.dto

import jakarta.validation.constraints.Email
import jakarta.validation.constraints.NotBlank

/** `POST /api/v1/auth/email/magic-link/request` — send a sign-in link to [email]. */
data class MagicLinkRequestDto(
    @field:NotBlank
    @field:Email
    val email: String,
)
