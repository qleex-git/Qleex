package com.qleex.notifications.content

/**
 * Result of [EmailTemplateRenderer.render]. Carries everything `EmailDeliveryService` and the
 * underlying `EmailProvider` need to fan out the message to a recipient.
 *
 * The eight required headers are populated by the renderer for every template. The set is
 * enforced by the provider layer (`OutgoingEmail.requireCompleteHeaders()`); a programming
 * error that drops one of them fail-fasts at send time rather than producing a non-compliant
 * message that we'd have to chase down via Postbox dashboards. Keys, in canonical casing:
 *
 *  • `List-Unsubscribe`               — RFC 8058: Manage / Unsubscribe URL + mailto fallback
 *  • `List-Unsubscribe-Post`          — RFC 8058: `List-Unsubscribe=One-Click`
 *  • `Auto-Submitted`                 — `auto-generated`; suppresses out-of-office bounces
 *  • `X-Auto-Response-Suppress`       — `All`; same intent for Outlook clients
 *  • `Precedence`                     — `bulk`; further mailbox-provider hint
 *  • `Message-ID`                     — deterministic `<{deliveryId}@qleex.com>`; webhook glue
 *  • `X-Qleex-Template`               — template name (`booking-confirmed`, `otp-login`, …)
 *  • `X-Qleex-Locale`                 — IETF tag (e.g. `ru` / `en`)
 */
data class EmailContent(
    val subject: String,
    val htmlBody: String,
    val plainBody: String,
    val previewText: String,
    val headers: Map<String, String>,
)
