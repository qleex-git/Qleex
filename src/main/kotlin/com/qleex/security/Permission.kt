package com.qleex.security

enum class Permission {
    // Users
    VIEW_USERS, CHANGE_USER_ROLE, CHANGE_USER_STATUS, SET_STAFF_PASSWORD,

    // Staff management. MANAGE_SUPPORT (grant to ADMIN+SUPER_ADMIN) lets any admin invite/remove
    // SUPPORT staff. Managing ADMINs stays gated on CHANGE_USER_ROLE (SUPER_ADMIN only).
    MANAGE_SUPPORT,

    // Masters. CHANGE_FEE_PROMOTION is intentionally split from CHANGE_PLATFORM_FEE so that
    // FINANCE retains the ability to fix flat rates (its core scope) while only ADMIN /
    // SUPER_ADMIN can grant or revoke the 0%-fee promotional window — that has revenue
    // implications and falls outside FINANCE's day-to-day responsibilities.
    VIEW_MASTERS_ADMIN, CHANGE_PLATFORM_FEE, CHANGE_FEE_PROMOTION, TOGGLE_FEATURED, MODERATE_PORTFOLIO, MANAGE_SERVICE_CATEGORIES,

    // V23 — master-PROFILE moderation (approve / reject / block a whole profile).
    // Separable from MODERATE_PORTFOLIO (per-photo) so a future role can be granted
    // one without the other. Mapped to SUPPORT / ADMIN / SUPER_ADMIN.
    MODERATE_MASTERS,

    // Bookings
    VIEW_BOOKINGS_ADMIN, MANAGE_BOOKINGS,

    // Payments
    VIEW_PAYMENTS, FORCE_CAPTURE, FORCE_CANCEL, VIEW_STUCK_PAYMENTS,

    // Payouts
    VIEW_PAYOUTS, RETRY_PAYOUT, VERIFY_PAYOUT_SETTINGS, REJECT_PAYOUT_SETTINGS, VIEW_PAYOUT_STATS,

    // Analytics
    VIEW_ANALYTICS, ACKNOWLEDGE_ALERTS,

    // Support Tickets
    VIEW_TICKETS, REPLY_TICKET, CHANGE_TICKET_STATUS,

    // Reviews
    MODERATE_REVIEWS,

    // Salons
    MANAGE_SALONS, OVERRIDE_SALON_LIFECYCLE, VIEW_SALONS_ADMIN,

    // Promo Codes
    MANAGE_PROMO_CODES,

    // Email — reactivate a hard-bounced / complaint-suppressed address.
    // Reactivation has reputational risk (re-attempting a known-bad address can poison
    // domain sender reputation). Gated to ADMIN+ only.
    MANAGE_EMAIL_SUPPRESSIONS,

    // Email — simulate a Postbox webhook event (Bounce/Complaint/Delivery/etc) for an
    // existing notification_delivery row, bypassing the HMAC-verified bridge. PR-23 plan
    // §13.6: ops tool to test the suppression flow end-to-end without sending real mail
    // and waiting for a real bounce. The simulated event mutates real DB state — every
    // call is audited and gated to ADMIN+. Mostly useful in staging; in prod it lets ops
    // verify a deployed handler change against a controlled delivery row.
    SIMULATE_POSTBOX_EVENT,

    // Email — read a notification_delivery row's metadata + persisted html_body /
    // plain_body for ops "what email did user X receive at HH:MM" debugging. PR-24
    // plan §13.2. Read-only (no DB mutation) — gated more broadly to SUPPORT+ so
    // first-line support can self-serve customer questions about specific emails.
    // Every access is audited because the rendered body may contain PII (recipient
    // name, booking details, payment amounts).
    VIEW_EMAIL_DELIVERIES,

    // Email — operator-initiated send-from-template tool. PR-26 plan §13.7. Picks
    // any registered MJML template, renders against operator-supplied JSON model,
    // and dispatches a real email to a real user. Used for one-off support
    // communications (resend a missed booking confirmation, custom aftercare
    // instructions, manual incident notification). The tool reuses the standard
    // delivery pipeline so kill-switch / suppression / consent gates apply
    // unchanged. Gated to ADMIN+ only — first-line SUPPORT shouldn't have the
    // ability to send arbitrary template + arbitrary model to arbitrary user
    // (phishing-shaped surface even when audited).
    SEND_AD_HOC_EMAIL,

    // Email — manage admin-driven marketing email campaigns (PR-§11.5). Covers
    // DRAFT CRUD, audience preview, schedule, cancel, pause, resume. NOT
    // granted to SUPPORT — campaigns reach 10k+ recipients with one click, so
    // the blast radius of a compromised admin must stay small. The dedicated
    // permission (instead of reusing SEND_AD_HOC_EMAIL) separates the two
    // operator surfaces in audit logs and lets product/SecOps grant the
    // narrower one to a future "marketing-only admin" role without exposing
    // the support-side ad-hoc tool.
    MANAGE_EMAIL_CAMPAIGNS,

    // Audit & Platform
    VIEW_AUDIT_LOG, VIEW_PLATFORM_STATS, VIEW_LOCATION_QUALITY, LOG_SECRET_ROTATION,

    // System
    VIEW_ACTUATOR,

    // Export (future, not assigned yet)
    EXPORT_USERS, EXPORT_AUDIT_LOG, EXPORT_PAYOUTS;

    val isDangerousWrite: Boolean get() = this in DANGEROUS_PERMISSIONS

    companion object {
        val DANGEROUS_PERMISSIONS = setOf(
            CHANGE_USER_ROLE, CHANGE_USER_STATUS, SET_STAFF_PASSWORD, CHANGE_PLATFORM_FEE,
            CHANGE_FEE_PROMOTION,
            FORCE_CAPTURE, FORCE_CANCEL, RETRY_PAYOUT, REJECT_PAYOUT_SETTINGS, MANAGE_BOOKINGS,
            OVERRIDE_SALON_LIFECYCLE,
            // LOG_SECRET_ROTATION writes to the immutable hash chain claiming
            // an out-of-band rotation occurred. False entries pollute the
            // forensic trail; gate behind SUPER_ADMIN + dangerous-write logger.
            LOG_SECRET_ROTATION,
            // SIMULATE_POSTBOX_EVENT mutates real notification_delivery state
            // (e.g. flipping a row to FAILED or adding to the suppression
            // list). Reversing a simulated suppression takes a separate
            // MANAGE_EMAIL_SUPPRESSIONS call; treat the underlying simulate
            // as dangerous-write so ops sees the audit trail in the
            // dangerous-write log.
            SIMULATE_POSTBOX_EVENT,
            // SEND_AD_HOC_EMAIL dispatches a real email to a real user from a
            // template the operator picked + model the operator supplied. The
            // recipient cannot tell that it's operator-initiated rather than
            // event-driven (same From, same DKIM, same compliance headers).
            // Reversing a wrongly-sent email is impossible — at most we can
            // send a follow-up apology. Treat as dangerous-write so the audit
            // row carries the operator-supplied reason for forensic queries.
            SEND_AD_HOC_EMAIL,
            // MANAGE_EMAIL_CAMPAIGNS schedules a marketing blast to up to
            // `audienceCap` (default 10k) recipients. The blast-radius is
            // 10000× SEND_AD_HOC_EMAIL — if SEND_AD_HOC_EMAIL requires a
            // documented operator reason then so must this. The audit row
            // ties the reason to the V25 audit chain for forensic queries
            // (post-mortem of "why did we send this to my mother-in-law").
            MANAGE_EMAIL_CAMPAIGNS,
        )
    }
}
