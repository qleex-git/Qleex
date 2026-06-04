package com.qleex.auth

import org.springframework.boot.context.properties.ConfigurationProperties

/**
 * Staff (ADMIN/SUPPORT) auth tuning.
 *
 * [otpRequired] — master switch for the mandatory email-OTP second factor. Default true; set
 *   false ONLY as break-glass during a Postbox outage (staff then sign in with email+password
 *   alone). Server-config only — never client-controllable. See docs/runbooks/staff-auth.md.
 * [preAuthTtlSeconds] — TTL of the step-1 → step-2 pre-auth token.
 */
@ConfigurationProperties(prefix = "app.auth.staff")
data class StaffAuthProperties(
    val maxFailedAttempts: Int = 5,
    val lockoutDurationMinutes: Long = 30,
    val passwordMinLength: Int = 12,
    val passwordMaxLength: Int = 128,
    val otpRequired: Boolean = true,
    val preAuthTtlSeconds: Long = 600,
    /** When true, staff with 0 passkeys are 409-gated into enrollment on /admin+/support.
     *  Default off — email-OTP stays the base method until a staff member opts into a passkey. */
    val mfaRequired: Boolean = false,
    /** Break-glass: when true, email-OTP is accepted even for passkey-enrolled staff (audited).
     *  Default off — once enrolled, the server requires WebAuthn/recovery (sticky). */
    val allowOtpFallback: Boolean = false,
)
