package com.qleex.auth.dto

import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.Size

data class RefreshRequestDto(
    @field:NotBlank
    val refreshToken: String,
    // Attacker-controlled and persisted verbatim into `refresh_tokens.device_id`
    // (unbounded `text`), and rotation now ADOPTS whatever is presented — so bound
    // it. The client mints a UUIDv4; 128 leaves room for other clients' formats.
    @field:Size(max = 128)
    val deviceId: String? = null,
)
