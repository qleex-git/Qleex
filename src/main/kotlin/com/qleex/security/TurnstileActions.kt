package com.qleex.security

/**
 * Stable per-endpoint action labels for Cloudflare Turnstile token binding.
 *
 * Frontend widgets at each form pass `action` to the Turnstile widget; the
 * resulting token is signed by Cloudflare with that action embedded in the
 * `action` field of the siteverify response. The backend then verifies the
 * action matches the endpoint that received the token (see VB4 in the
 * 2026-05-09 audit), preventing a token issued for /register from being
 * replayed against /staff_login.
 *
 * Naming convention: `<role>_<action>` snake_case. Keep in lock-step with the
 * `action` prop wired in `qleex-web/src/components/auth/TurnstileWidget.tsx`
 * — a frontend / backend mismatch on this string causes 100% rejection at
 * the offending endpoint.
 */
object TurnstileActions {
    const val PHONE_OTP_REQUEST = "phone_otp_request"
    const val EMAIL_OTP_REQUEST = "email_otp_request"
    const val STAFF_LOGIN = "staff_login"
    const val STAFF_EMAIL_OTP_REQUEST = "staff_email_otp_request"
    const val STAFF_EMAIL_OTP_VERIFY = "staff_email_otp_verify"

    // Email-management surface (PR-8 of email-system plan §9.6). Bound to the
    // OTP-issuing endpoints only (add, change-request) — verify endpoints are
    // already protected by the 5-attempt cap on a code that's <2 min fresh, so
    // adding Turnstile there would be friction without security gain.
    const val EMAIL_ADD_REQUEST = "email_add_request"
    const val EMAIL_CHANGE_REQUEST = "email_change_request"

    // Magic-link sign-in. Distinct action so a token minted for the email-OTP
    // form can't be replayed against the magic-link form (action-binding).
    const val MAGIC_LINK_REQUEST = "magic_link_request"
}
