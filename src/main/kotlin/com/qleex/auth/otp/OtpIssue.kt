package com.qleex.auth.otp

import java.time.Instant
import java.util.UUID

data class OtpIssue(
    val otpId: UUID,
    val code: String,
    val expiresAt: Instant,
) {
    // Never let the plaintext OTP leak into logs via an accidental `log.x("... {}", issue)`.
    override fun toString(): String = "OtpIssue(otpId=$otpId, code=***, expiresAt=$expiresAt)"
}
