package com.qleex.auth.dto

import jakarta.validation.constraints.Email
import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.Size

/** `POST /api/v1/auth/email/magic-link/request` — send a sign-in link to [email]. */
data class MagicLinkRequestDto(
    // RFC 5321 cap — @Email has no length bound; stop unbounded input before DB/SERIALIZABLE work.
    @field:NotBlank
    @field:Email
    @field:Size(max = 254)
    val email: String,
)
