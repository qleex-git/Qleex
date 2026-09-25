package com.qleex.auth.dto

import com.qleex.auth.otp.OTP_CODE_MESSAGE
import com.qleex.auth.otp.OTP_CODE_REGEX
import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.Pattern
import jakarta.validation.constraints.Size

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
    /** Step-2 method the FE must run: `WEBAUTHN` (passkey) or `EMAIL_OTP`. Null on break-glass. */
    val mfaMethod: String? = null,
)

/** Request of staff login STEP 2 via WebAuthn (`/auth/staff/login/webauthn/{options,verify}`). */
data class StaffWebauthnLoginDto(
    @field:NotBlank
    val preAuthToken: String,
    /** Browser assertion JSON (from @simplewebauthn startAuthentication); required only on verify. */
    val assertion: String? = null,
    // Bounded: persisted verbatim into refresh_tokens.device_id and adopted on
    // rotation — see RefreshRequestDto for the full rationale.
    @field:Size(max = 128)
    val deviceId: String? = null,
)

/** Request of staff login STEP 2 via a recovery code (`/auth/staff/login/recovery`). */
data class StaffRecoveryLoginDto(
    @field:NotBlank
    val preAuthToken: String,
    @field:NotBlank
    val recoveryCode: String,
    // Bounded: persisted verbatim into refresh_tokens.device_id and adopted on
    // rotation — see RefreshRequestDto for the full rationale.
    @field:Size(max = 128)
    val deviceId: String? = null,
)

/** Request of staff login STEP 2 (`/auth/staff/login/verify`). */
data class StaffLoginVerifyDto(
    @field:NotBlank
    val preAuthToken: String,
    @field:NotBlank
    @field:Pattern(regexp = OTP_CODE_REGEX, message = OTP_CODE_MESSAGE)
    val code: String,
    // Bounded: persisted verbatim into refresh_tokens.device_id and adopted on
    // rotation — see RefreshRequestDto for the full rationale.
    @field:Size(max = 128)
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

/** Request of staff passkey registration finish (`/app/me/mfa/register/verify`). */
data class StaffMfaRegisterDto(
    /** Browser registration JSON (from @simplewebauthn startRegistration). */
    @field:NotBlank
    val response: String,
    val label: String? = null,
)

/** A registered passkey, for the staff security settings list. */
data class StaffCredentialDto(
    val id: java.util.UUID,
    val label: String?,
    val createdAt: java.time.Instant,
    val lastUsedAt: java.time.Instant?,
)
