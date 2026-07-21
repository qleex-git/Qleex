package com.qleex.common.response

enum class ErrorCode {
    VALIDATION_ERROR,
    NOT_FOUND,
    BUSINESS_RULE,
    UNAUTHORIZED,
    FORBIDDEN,
    RATE_LIMITED,
    OTP_EXPIRED,
    OTP_MAX_ATTEMPTS,
    OTP_RATE_LIMITED,
    OTP_COOLDOWN,
    OTP_INVALID_IDENTIFIER,
    SENDER_NOT_AVAILABLE,
    OAUTH_PROVIDER_DISABLED,
    TMA_INITDATA_EXPIRED,
    TMA_INITDATA_REPLAY,
    TMA_INITDATA_INVALID,
    SLUG_TAKEN,
    SLUG_COOLDOWN,
    DISPLAY_NAME_MISMATCH,          // RETIRED 2026-06-13 (74e97b6a): containment rule dropped — displayName is now the single source of truth. Kept for wire/SDK compatibility; no longer thrown.
    MAX_RESCHEDULES_REACHED,
    BOOKING_INVALID_STATUS_TRANSITION,
    DATA_EXPORT_RATE_LIMITED,
    EARNINGS_EXPORT_RATE_LIMITED,
    PROVIDER_UNAVAILABLE,
    CONCURRENT_MODIFICATION,
    CLIENT_PHONE_TAKEN,            // T1.1 — promoting a stub: the phone already belongs to another client (offer merge)
    INTERNAL_ERROR,

    // Email management (PR-3 of email-system plan, §1).
    EMAIL_ALREADY_VERIFIED,        // user already has verified EMAIL identity (during add)
    EMAIL_ALREADY_TAKEN,           // another user already has this email verified
    EMAIL_NO_VERIFIED_IDENTITY,    // change-request when user has no email yet
    EMAIL_CHANGE_COOLDOWN,         // change-request inside 48h cooldown
    EMAIL_CHANGE_PENDING,          // change-request while another change is mid-flow
    EMAIL_NO_PENDING_CHANGE,       // confirm without active pending row
    EMAIL_REVERT_EXPIRED,          // 24h revert window passed
    EMAIL_REVERT_INVALID_TOKEN,    // token tampered/malformed/already-consumed
    EMAIL_CHANGE_CONFLICT,         // SERIALIZABLE race — two parallel confirm/revert; client retries
    EMAIL_REQUIRED_FOR_BOOKING,    // booking-create without verified email (PR-6)
    EMAIL_ABUSE_FROZEN,            // EmailAbuseDetector — 3+ unique target addresses in 1h (PR-8)
    EMAIL_TURNSTILE_FAILED,        // CAPTCHA failed on add/change-request (PR-8)
    EMAIL_REQUIRED_FOR_PAYMENT,    // payment-create without verified email (post-cutover)
    EMAIL_DOMAIN_THROTTLED,        // EmailDomainSignupThrottle — 10+ signups per non-exempt domain in 1h (PR-30 §9.2)
    EMAIL_IP_BLOCK_THROTTLED,      // EmailIpBlockSignupThrottle — 20+ signups per /24 (or /48 IPv6) in 1h (PR-34 §9.3 row 4)
    EMAIL_DISPOSABLE_DOMAIN_BLOCKED, // EmailDisposableDomainBlocklist — domain in DISPOSABLE_DOMAINS set, flag enabled (PR-35 §9.3 row 5)
    EMAIL_CAMPAIGN_NOT_FOUND,      // /admin/email-campaigns/{id} — id does not exist
    EMAIL_CAMPAIGN_NOT_MUTABLE,    // attempt to mutate a non-DRAFT campaign (PR-§11.5 B1)
    EMAIL_CAMPAIGN_INVALID_AUDIENCE_FILTER, // audienceFilter not well-formed JSON (PR-§11.5 B1)
    EMAIL_CAMPAIGN_AUDIENCE_OVER_CAP, // /schedule refused — resolved audience > audience-cap (PR-§11.5 B3)
    EMAIL_CAMPAIGN_INVALID_STATE_TRANSITION, // /schedule, /cancel, /pause, /resume — current status not transition-from (PR-§11.5 B3)
    EMAIL_CAMPAIGN_INVALID_SCHEDULE_TIME, // scheduledAt in the past (PR-§11.5 B3)
    EMAIL_CAMPAIGN_NOT_APPROVED, // /schedule on a campaign with approved_by_user_id IS NULL (V56 two-operator rule)
    EMAIL_CAMPAIGN_SELF_APPROVAL_FORBIDDEN, // /approve where approver == createdByUserId (V56 two-operator rule)

    // Phone management (Stage 3 of plan snazzy-swinging-river.md). Mirror of email codes.
    PHONE_ALREADY_VERIFIED,        // user already has verified PHONE identity (during add)
    PHONE_ALREADY_TAKEN,           // another user already has this phone verified
    PHONE_NO_VERIFIED_IDENTITY,    // change-request when user has no phone yet
    PHONE_CHANGE_COOLDOWN,         // change-request inside 48h cooldown
    PHONE_CHANGE_PENDING,          // change-request while another change is mid-flow
    // Note: no PHONE_REVERT_EXPIRED / PHONE_REVERT_INVALID_TOKEN — the
    // /public/phone/revert endpoint returns HTML pages (browser-rendered),
    // not JSON envelopes, so a wire-level error code is never read by any
    // client. The HTML body itself carries the user-facing copy.
    // No PHONE_CHANGE_CONFLICT — GlobalExceptionHandler.handleSerializationConflict
    // surfaces every Postgres SQLState 40001 with EMAIL_CHANGE_CONFLICT. Both
    // surfaces share the same "retry" semantics so the frontend treats them
    // identically; adding a phone-tagged variant would require introspecting
    // the failing tx to pick the right enum, which has no UX value.
    PHONE_MANAGEMENT_DISABLED,     // app.phone.management.enabled=false OR staff role

    // Identity management (Stage 4 of plan snazzy-swinging-river.md).
    IDENTITY_ALREADY_BOUND,        // provider sub bound to another user
    IDENTITY_ALREADY_CONNECTED,    // this user already has the same provider
    IDENTITY_LAST_REMAINING,       // disconnect would leave 0 verified identities
    IDENTITY_NOT_FOUND,            // disconnect for provider not connected
    IDENTITY_MANAGEMENT_DISABLED,  // app.identity.management.enabled=false
    IDENTITY_USE_DEDICATED_SURFACE, // disconnect EMAIL/PHONE via identities — use change-flow
    IDENTITY_NONCE_INVALID,        // connect nonce missing / mismatched / consumed
    IDENTITY_STAFF_BLOCKED,        // staff cannot attach OAuth / TG identities
    IDENTITY_TELEGRAM_LINK_PENDING, // rapid re-issue inside TTL (idempotent reuse path)

    // Two-stage registration (split-consent flow, app.auth.split-consent.enabled).
    REGISTRATION_PENDING_INVALID,  // /complete: token unknown or already consumed
    REGISTRATION_PENDING_EXPIRED,  // /complete: token past expires_at

    /**
     * /complete: client sent ageDeclared=true but birthDate is < 18 years from
     * server clock — bypass attempt detected. Counter
     * `auth.registration.age_declaration_mismatch` + AGE_DECLARATION_MISMATCH
     * audit row + 400 response.
     */
    AGE_DECLARATION_MISMATCH,

    /**
     * /auth/refresh: a just-rotated refresh token was replayed by the SAME device
     * inside the reuse-leeway grace window — a benign client race, NOT a stolen-
     * token reuse. Returned as 409 (distinct from the 401 of terminal auth
     * failures) so the BFF preserves the already-rotated `qleex_rt` cookie and the
     * client retry recovers instead of being logged out. See
     * [com.qleex.auth.RefreshGraceConflictException].
     */
    REFRESH_GRACE_RETRY,

    /**
     * /auth/refresh: the request surface (master/admin/support/client) differs from
     * the surface the refresh token was minted for. The RT itself is INTACT and
     * still valid on its own surface — this is a routing/scope failure, not a dead
     * session. Returned as 409 (distinct from the 401 of terminal auth failures) so
     * the BFF preserves `qleex_rt` instead of deleting it: the cookie may be shared
     * with the surface where the session IS legitimate, and wiping it there logged
     * the user out of every surface at once. See
     * [com.qleex.auth.RefreshSurfaceMismatchException].
     */
    REFRESH_SURFACE_MISMATCH,

    // Referral programme (app.referral.enabled).
    REFERRAL_DISABLED,             // feature flag off — /app/referrals/** unavailable
    REFERRAL_CODE_INVALID,         // unknown code, wrong type, disabled, or ownerless
    REFERRAL_ALREADY_CLAIMED,      // invitee already attributed (also the uq_referrals_invitee race loser)
    REFERRAL_WINDOW_EXPIRED,       // user.createdAt older than app.referral.claim-window-hours
    REFERRAL_NOT_ELIGIBLE,         // invitee already has a COMPLETED booking
    REFERRAL_SELF_CLAIM,           // caller owns the code — cannot invite themselves
}
