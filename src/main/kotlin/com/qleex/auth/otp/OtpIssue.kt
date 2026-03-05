package com.qleex.auth.otp

import java.time.Instant
import java.util.UUID

data class OtpIssue(
    val otpId: UUID,
    val code: String,
    val expiresAt: Instant,
)
