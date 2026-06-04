package com.qleex.auth.dto

import jakarta.validation.constraints.NotBlank

/**
 * Response of staff login STEP 1 (`/auth/staff/login`).
 * Normal path: `otpRequired=true` + `preAuthToken` (feed it to step 2 with the email-OTP).
 * Break-glass (OTP disabled server-side): `otpRequired=false` + issued tokens.
 * No account-specific data (e.g. mustChangePassword) is exposed before OTP proof.
 */
data class StaffLoginStep1ResponseDto(
    val otpRequired: Boolean,
    val preAuthToken: String? = null,
    val accessToken: String? = null,
    val refreshToken: String? = null,
    val tokenType: String? = null,
    val mustChangePassword: Boolean? = null,
)

/** Request of staff login STEP 2 (`/auth/staff/login/verify`). */
data class StaffLoginVerifyDto(
    @field:NotBlank
    val preAuthToken: String,
    @field:NotBlank
    val code: String,
    val deviceId: String? = null,
)

/** Response of staff login STEP 2 — issued tokens + forced-password-change flag. */
data class StaffLoginVerifyResponseDto(
    val accessToken: String,
    val refreshToken: String,
    val tokenType: String = "Bearer",
    val mustChangePassword: Boolean = false,
)

/** Request of staff self-service password change (`/auth/staff/password/change`). */
data class StaffChangePasswordDto(
    @field:NotBlank
    val currentPassword: String,
    @field:NotBlank
    val newPassword: String,
)

/** Request of staff email confirm via invite link (`/auth/staff/confirm-email`). */
data class StaffConfirmEmailDto(
    @field:NotBlank
    val token: String,
)
