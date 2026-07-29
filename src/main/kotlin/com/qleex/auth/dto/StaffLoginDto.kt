package com.qleex.auth.dto

import com.qleex.common.json.NormalizedEmailDeserializer
import jakarta.validation.constraints.Email
import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.Size
import tools.jackson.databind.annotation.JsonDeserialize

data class StaffLoginDto(
    @field:NotBlank
    @field:Email
    @JsonDeserialize(using = NormalizedEmailDeserializer::class)
    val email: String,

    @field:NotBlank
    @field:Size(min = 12, max = 128)
    val password: String,

    // Bounded: persisted verbatim into refresh_tokens.device_id and adopted on
    // rotation — see RefreshRequestDto for the full rationale.
    @field:Size(max = 128)
    val deviceId: String? = null,
)
