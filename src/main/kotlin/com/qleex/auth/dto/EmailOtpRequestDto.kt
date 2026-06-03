package com.qleex.auth.dto

import jakarta.validation.constraints.Email
import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.Size

data class EmailOtpRequestDto(
    // RFC 5321 cap — @Email has no length bound; stop unbounded input before DB work.
    @field:NotBlank
    @field:Email
    @field:Size(max = 254)
    val email: String,
)
