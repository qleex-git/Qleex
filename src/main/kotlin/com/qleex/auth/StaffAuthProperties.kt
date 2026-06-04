package com.qleex.auth

import org.springframework.boot.context.properties.ConfigurationProperties

/**
 * Staff (ADMIN/SUPPORT) auth tuning.
 *
 * [otpRequired] — master switch for the mandatory email-OTP second factor. Default true; set
 *   false ONLY as break-glass during a Postbox outage (staff then sign in with email+password
 *   alone). Server-config only — never client-controllable. See docs/runbooks/staff-auth.md.
 * [legacyLoginEnabled] — transitional: while true the legacy staff paths (client email-OTP
 *   accepting staff + the legacy staff-email-OTP endpoints) stay live so the backend can deploy
 *   before the frontend switches flows. Flip false (cleanup deploy) once the new flow is live e2e.
 * [preAuthTtlSeconds] — TTL of the step-1 → step-2 pre-auth token.
 */
@ConfigurationProperties(prefix = "app.auth.staff")
data class StaffAuthProperties(
    val maxFailedAttempts: Int = 5,
    val lockoutDurationMinutes: Long = 30,
    val passwordMinLength: Int = 12,
    val passwordMaxLength: Int = 128,
    val otpRequired: Boolean = true,
    val legacyLoginEnabled: Boolean = true,
    val preAuthTtlSeconds: Long = 600,
)
