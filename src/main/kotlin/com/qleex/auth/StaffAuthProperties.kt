package com.qleex.auth

import org.springframework.boot.context.properties.ConfigurationProperties

@ConfigurationProperties(prefix = "app.auth.staff")
data class StaffAuthProperties(
    val maxFailedAttempts: Int = 5,
    val lockoutDurationMinutes: Long = 30,
    val passwordMinLength: Int = 12,
    val passwordMaxLength: Int = 128,
    /**
     * Master switch for the mandatory email-OTP second factor on staff login.
     * Default true. Set false ONLY as break-glass during a Postbox outage (staff
     * then sign in with email+password alone). Server-config only — never
     * client-controllable. See docs/runbooks/staff-auth.md.
     */
    val otpRequired: Boolean = true,
    /**
     * Transitional flag: while true the legacy staff paths (client email-OTP
     * accepting staff + `/staff/email/*`) stay live so the backend can deploy
     * before the frontend switches flows. Flip false (cleanup deploy) once the
     * new password→OTP flow is live end-to-end.
     */
    val legacyLoginEnabled: Boolean = true,
    /** TTL of the step-1 → step-2 pre-auth token (seconds). */
    val preAuthTtlSeconds: Long = 600,
)
