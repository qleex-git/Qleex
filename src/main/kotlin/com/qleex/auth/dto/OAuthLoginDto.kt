package com.qleex.auth.dto

import jakarta.validation.Valid
import jakarta.validation.constraints.NotBlank

data class OAuthLoginDto(
    @field:NotBlank
    val idToken: String,

    val deviceId: String? = null,

    /** Optional registration bundle (see [RegistrationDataDto]). */
    @field:Valid
    val registrationData: RegistrationDataDto? = null,
)
