package com.qleex.auth

import jakarta.annotation.PostConstruct
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Component

/**
 * Single source of truth for the `app.auth.phone.enabled` runtime gate.
 *
 * Phone-OTP is **client + master only** by design — admin and support
 * sub-sites authenticate via email-OTP (or staff email+password) ONLY.
 * Two enforcement layers:
 *
 *  1. **Surface check ([isStaffSubdomain])** — rejects requests whose
 *     resolved [StaffAudience] is non-null (host = `admin.*` / `support.*`).
 *     Returns 404 indistinguishable from the global-disabled path so
 *     scanners can't enumerate "phone-OTP exists but is gated".
 *  2. **Role check** — enforced in [AuthService.issueTokensForUser]:
 *     even if a curl hits `/auth/phone/verify` with a spoofed Host header
 *     and lands on an existing user whose [com.qleex.users.enums.Role] is
 *     staff (SUPPORT / FINANCE / ADMIN / SUPER_ADMIN), the login is
 *     rejected with a generic 401 (BadCredentials). Defense-in-depth
 *     against subdomain-detection bugs + accidentally phone-linked staff
 *     identities.
 *
 * Use [require] (with the request `Host` header) in `AuthController`
 * phone endpoints; the controller emits the disabled-hit audit + metric
 * BEFORE this throws so observability captures the call regardless of
 * whether it reached the 404 path.
 *
 * The bean prints its effective state on boot so operators can confirm the flag
 * via container logs without hitting `/actuator/info`.
 */
@Component
class PhoneAuthFeatureFlag(private val props: PhoneAuthProperties) {
    private val log = LoggerFactory.getLogger(PhoneAuthFeatureFlag::class.java)

    val isEnabled: Boolean get() = props.enabled

    /**
     * Throws [PhoneAuthDisabledException] (→ HTTP 404) when phone-auth is OFF
     * OR when the request originates from an admin/support sub-site. The 404
     * envelope is the same in both cases — staff sites look like they simply
     * don't have a phone-OTP endpoint, which is the intended UX.
     */
    fun require(host: String? = null) {
        if (!props.enabled) throw PhoneAuthDisabledException()
        if (isStaffSubdomain(host)) throw PhoneAuthDisabledException()
    }

    /**
     * Returns true if the `Host` header resolves to an admin or support
     * sub-site. Exposed for controllers that need the boolean for audit
     * tagging (e.g. distinguishing "global off" from "staff sub-site hit"
     * in metrics) — the throw path goes through [require].
     */
    fun isStaffSubdomain(host: String?): Boolean = StaffAudience.fromHost(host) != null

    @PostConstruct
    fun logState() {
        if (props.enabled) {
            log.info("phone-auth=enabled (app.auth.phone.enabled=true) — client/master sub-sites only; admin/support always 404. SmsSenderStartupValidator active on prod/staging.")
        } else {
            log.info("phone-auth=disabled (app.auth.phone.enabled=false) — sms-validator skipped, /auth/phone/* return 404")
        }
    }
}
