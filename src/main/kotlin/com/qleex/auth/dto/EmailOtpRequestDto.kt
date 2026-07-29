package com.qleex.auth.dto

import com.qleex.common.json.NormalizedEmailDeserializer
import jakarta.validation.constraints.Email
import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.Size
import tools.jackson.databind.annotation.JsonDeserialize

data class EmailOtpRequestDto(
    // RFC 5321 cap — @Email has no length bound; stop unbounded input before DB work.
    @field:NotBlank
    @field:Email
    @field:Size(max = 254)
    @JsonDeserialize(using = NormalizedEmailDeserializer::class)
    val email: String,
)
