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
    /** When true, granting ADMIN/SUPER_ADMIN requires a SECOND SUPER_ADMIN to approve (dual control).
     *  Default off. PRECONDITION: ≥2 active SUPER_ADMINs (else grants deadlock — a sole SUPER_ADMIN
     *  can't approve their own request). StaffAuthStartupValidator warns when enabled with <2. */
    val dualControlRequired: Boolean = false,
    /** TTL (hours) of a pending dual-control grant request before the expiry sweep marks it EXPIRED. */
    val grantRequestTtlHours: Long = 72,
    /** Optional role-expiry warning lead times (days) for time-bound staff roles (Phase 3b). */
    val roleExpiryWarnDays: List<Long> = listOf(7, 1),
    /** When true, staff passwords are checked against HIBP (k-anonymity range API). Default off;
     *  fail-OPEN on API error/timeout so an outage never blocks a legitimate password change. */
    val breachCheckEnabled: Boolean = false,
    /** When true, a staff login from a new geo / rapid relocation emits an alert + audit (Phase 4a).
     *  Default off. Detection is always FAIL-OPEN — it never blocks or delays a login. */
    val loginRiskAlertsEnabled: Boolean = false,
    /** Optional inbox that also receives staff security alerts (e.g. security@qleex.com). Blank = owner-only. */
    val securityAlertEmail: String = "",
    /** A location change within this many hours is flagged as a rapid relocation (impossible-travel proxy). */
    val rapidRelocationHours: Long = 6,
)
