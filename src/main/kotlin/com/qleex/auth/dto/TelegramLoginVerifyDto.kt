package com.qleex.auth.dto

import com.qleex.auth.otp.OTP_CODE_MESSAGE
import com.qleex.auth.otp.OTP_CODE_REGEX
import jakarta.validation.Valid
import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.Pattern
import jakarta.validation.constraints.Size

data class TelegramLoginVerifyDto(
    @field:NotBlank
    val sessionToken: String,

    @field:NotBlank
    @field:Pattern(regexp = OTP_CODE_REGEX, message = OTP_CODE_MESSAGE)
    val code: String,

    // Bounded: persisted verbatim into refresh_tokens.device_id and adopted on
    // rotation — see RefreshRequestDto for the full rationale.
    @field:Size(max = 128)
    val deviceId: String? = null,

    /** Optional registration bundle (see [RegistrationDataDto]). */
    @field:Valid
    val registrationData: RegistrationDataDto? = null,
)
