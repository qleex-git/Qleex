package com.qleex.auth.dto

import jakarta.validation.Valid
import jakarta.validation.constraints.Email
import jakarta.validation.constraints.NotBlank

data class EmailOtpVerifyDto(
    @field:NotBlank
    @field:Email
    val email: String,

    @field:NotBlank
    val code: String,

    val deviceId: String? = null,

    /** Optional registration bundle (see [RegistrationDataDto]). */
    @field:Valid
    val registrationData: RegistrationDataDto? = null,
)
