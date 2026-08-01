package com.qleex.notifications.content

import org.springframework.context.MessageSource
import org.springframework.stereotype.Component
import org.thymeleaf.context.Context
import org.thymeleaf.spring6.SpringTemplateEngine
import java.util.Locale
import java.util.UUID

/**
 * Renders an email template + its plain-text companion through Thymeleaf and returns an
 * [EmailContent] with the eight required compliance headers pre-populated.
 *
 * Design notes:
 *
 *  - The HTML body is the build-time-compiled react-email output from `templates/email/<name>.html`.
 *    Thymeleaf processes it for variable substitution + i18n at request time. The plain-text
 *    body is rendered from `templates/email/<name>.txt` (TEXT mode) so `[[${var}]]` substitutes
 *    without HTML escaping.
 *  - Subject + previewText come from the i18n bundle (`<template>.subject`, `<template>.preview`)
 *    rather than from the model — keeps templates fully visual and i18n centralised.
 *  - Headers are populated unconditionally for every render. The provider layer
 *    (`OutgoingEmail.requireCompleteHeaders()`) re-asserts the contract; if a future renderer
 *    refactor drops one we fail-fast at send time, not silently in production.
 *
 * Caller contract — [render]:
 *  - `template` is the bare template name without extension (`booking-confirmed`, `otp-login`).
 *  - `locale` drives MessageSource lookups; English fallback is the bundle default.
 *  - `model` carries data values (service name, formatted date, masked phone, etc.) AND the
 *    role-aware copy strings the renderer expects (`heading`, `intro`, `ctaLabel`, …) — these
 *    are pre-resolved by the caller because the role variants need composite logic
 *    ([role][category]) that's cleaner in Kotlin than in Thymeleaf SpEL.
 *  - `unsubscribeUrl` becomes the `List-Unsubscribe` header value AND the footer link target.
 *  - `deliveryId` becomes the deterministic `Message-ID` so webhook events can correlate back.
 *
 * Public read-only field [REQUIRED_HEADERS] is consulted by [OutgoingEmail.requireCompleteHeaders]
 * — keep both in lock-step.
 */
@Component
class EmailTemplateRenderer(
    private val emailTemplateEngine: SpringTemplateEngine,
    private val emailMessageSource: MessageSource,
) {
    fun render(input: RenderInput): EmailContent {
        val locale = input.locale
        val template = input.template
        // Auto-inject the per-category purpose-of-processing disclosure from the i18n
        // bundle BEFORE applying the caller's model — `setVariables` calls Map.putAll,
        // so a model entry for `reasonForReceipt` overwrites the auto-injected value
        // (legitimate use: a future template with caller-supplied per-recipient context).
        // The asymmetry: `subject` and `previewText` are set AFTER `setVariables` below
        // and so cannot be overridden by the caller — they are always renderer-owned.
        // PR-32 §7.1 — 152-ФЗ ст.10.
        val category = PurposeCategory.forTemplate(template)
        val autoReason = emailMessageSource.getMessage("footer.reason.${category.key}", null, locale)
        val ctx = Context(locale).apply {
            setVariable("reasonForReceipt", autoReason)
            setVariables(input.model)
        }

        val subject = emailMessageSource.getMessage("$template.subject", null, locale)
        val previewText = emailMessageSource.getMessage(
            "$template.preview",
            input.previewArgs,
            locale,
        )

        // Inject the resolved subject / preview INTO the template context so the template
        // substitutes them correctly (the react-email Layout references `${subject}` and
        // `${previewText}` in its <head> / preview text). The model the caller passed wins
        // on any key clash; subject / preview are renderer-owned.
        ctx.setVariable("subject", subject)
        ctx.setVariable("previewText", previewText)
        // ADR 0012 — the react-email Layout binds the runtime locale to the `<html lang>`
        // attribute via `th:lang="${langTag}"`; set unconditionally.
        ctx.setVariable("langTag", locale.toLanguageTag())

        // Post-Phase-4b (ADR 0012) — react-email is the only engine. Both the
        // rendered HTML and the hand-written plain-text companion live under
        // `templates/email/`.
        val rawHtmlBody = emailTemplateEngine.process("email/$template", ctx)
        // Secondary defence against Gmail's "•••" collapse — the PRIMARY fix is the
        // unique X-Entity-Ref-ID header (set below), which stops Gmail threading the
        // messages in the first place. This per-send hidden marker just makes the body
        // bytes unique too (display:none, a standard preheader idiom). Injected
        // post-render so the SHA-pinned shared react-email Layout stays untouched.
        val htmlBody = injectAntiTrimMarker(rawHtmlBody, input.deliveryId)
        val plainBody = emailTemplateEngine.process("email/$template.txt", ctx)

        val unsubscribeMailto = "mailto:unsubscribe@qleex.com?subject=Unsubscribe%20$template"
        val headers = mapOf(
            "List-Unsubscribe" to "<${input.unsubscribeUrl}>, <$unsubscribeMailto>",
            "List-Unsubscribe-Post" to "List-Unsubscribe=One-Click",
            // RFC 3834 §5: `auto-replied` for messages issued in direct response to a user
            // action (booking confirmation, OTP, password reset); `auto-generated` for
            // periodic / scheduled messages with no user trigger (digest, retention reminder).
            // Wrong tag here lets Smart Reply / out-of-office reply-loop our transactional
            // mail back at us; default is `auto-replied` (safer for the larger user-triggered
            // surface) and callers explicitly mark scheduler-driven jobs as `auto-generated`.
            // Audit-2026-05-09 finding (Phase 7).
            "Auto-Submitted" to input.autoSubmittedKind.headerValue,
            "X-Auto-Response-Suppress" to "All",
            "Precedence" to "bulk",
            // Deterministic Message-ID lets the webhook receiver correlate Postbox events back to
            // our delivery row even if Postbox's own MessageID column drifts. Format follows
            // RFC 5322 angle-bracket convention.
            "Message-ID" to "<${input.deliveryId}@qleex.com>",
            // Gmail threads our near-identical transactional mail together and then
            // collapses the repeated body behind the "•••" (trimmed content) button.
            // A unique-per-message X-Entity-Ref-ID makes Gmail treat each as a distinct
            // entity and NOT thread them — the documented fix. (A hidden HTML marker
            // alone doesn't help: Gmail's quote-detection ignores invisible nodes.)
            // Intentionally NOT a compliance header → not in REQUIRED_HEADERS.
            "X-Entity-Ref-ID" to input.deliveryId.toString(),
            "X-Qleex-Template" to template,
            "X-Qleex-Locale" to locale.toLanguageTag(),
        )

        return EmailContent(
            subject = subject,
            htmlBody = htmlBody,
            plainBody = plainBody,
            previewText = previewText,
            headers = headers,
        )
    }

    /**
     * Append a per-send, invisible uniqueness marker just before `</body>` so two
     * otherwise-identical Qleex emails (same template + footer) never present a
     * byte-identical trailing block. Gmail's "trimmed content" (•••) heuristic
     * collapses a message's tail when it matches the previous threaded message;
     * the unique [deliveryId] defeats that match. `display:none` (plus belt-and-
     * braces zero-metrics) keeps it visually absent and is a standard preheader
     * idiom — deliberately NOT the transparent-text trick that trips spam filters.
     * Inserted at the LAST `</body>` (case-insensitive) and falls back to append
     * if the tag is missing, so a malformed template can never lose the marker.
     */
    private fun injectAntiTrimMarker(html: String, deliveryId: UUID): String {
        val marker =
            "<span style=\"display:none;font-size:0;line-height:0;max-height:0;" +
                "overflow:hidden;mso-hide:all;\">ref:$deliveryId</span>"
        val idx = html.lastIndexOf("</body>", ignoreCase = true)
        return if (idx >= 0) html.substring(0, idx) + marker + html.substring(idx) else html + marker
    }

    /**
     * 152-ФЗ ст.10 mandates that every email tells the recipient WHY they are
     * receiving it — the "purpose of processing personal data" disclosure.
     * Per-template phrasing is overkill (~32 distinct lines to maintain); we
     * group templates into 8 semantic categories and emit one disclosure
     * sentence per category from `legal{,_ru}.properties`. Adding a new
     * template REQUIRES updating [TEMPLATE_CATEGORIES] — otherwise
     * [forTemplate] throws and the registry-audit test fails fast.
     */
    enum class PurposeCategory(val key: String) {
        SECURITY("security"),
        OTP("otp"),
        EMAIL_MANAGEMENT("email_management"),
        LIFECYCLE("lifecycle"),
        BOOKING("booking"),
        RECEIPT("receipt"),
        ENGAGEMENT("engagement"),
        // Marketing-consent-gated win-back / re-engagement nudges (38-ФЗ). Distinct
        // from ENGAGEMENT (activity digests): sent to LAPSED users by campaign logic,
        // so the disclosure must state the reason + that they can unsubscribe.
        RETENTION("retention"),
        GIFT_CARD_RECIPIENT("gift_card_recipient"),
        // PR-§11.5 — admin-authored marketing campaigns. Strict opt-in
        // (MarketingConsentGate.mayReceiveCampaign requires GRANTED, not
        // just non-DENIED). 38-ФЗ category for List-Unsubscribe routing
        // via SuppressionCategory.PROMO_CAMPAIGNS.
        MARKETING("marketing"),
        ;

        companion object {
            // Single source of truth. Keep in lock-step with
            // EmailPreviewFixtures.ALL_TEMPLATES — the registry-audit test verifies that.
            private val TEMPLATE_CATEGORIES: Map<String, PurposeCategory> = mapOf(
                // SECURITY: account-takeover defense surface
                "password-changed" to SECURITY,
                "new-device-login" to SECURITY,
                "new-device-login-master" to SECURITY,
                "account-locked" to SECURITY,
                "email-change-alert" to SECURITY,
                // OTP: a code or magic-link the user is about to use to sign in
                "otp-login" to OTP,
                "otp-login-master" to OTP, // 2026-06 master-branded
                // 2026-05-22 Phase C: per-staff-sub-site variants routed by Origin
                "otp-login-admin" to OTP,
                "otp-login-support" to OTP,
                // 2026-05-22 Phase C+: admin variants for lifecycle security emails (SECURITY category)
                "password-changed-admin" to SECURITY,
                "account-locked-admin" to SECURITY,
                "new-device-login-admin" to SECURITY,
                // Phase C+ part 2: email-change family admin variants
                "email-add-verify-admin" to SECURITY,
                "email-change-verify-admin" to SECURITY,
                "email-change-alert-admin" to SECURITY,
                "email-changed-confirmed-admin" to SECURITY,
                "email-reverted-admin" to SECURITY,
                "magic-link-login" to OTP,
                "magic-link-login-master" to OTP,
                "email-add-verify" to OTP,
                "email-change-verify" to OTP,
                // EMAIL_MANAGEMENT: post-change confirmations
                "email-changed-confirmed" to EMAIL_MANAGEMENT,
                "email-reverted" to EMAIL_MANAGEMENT,
                // LIFECYCLE: account-level state
                "account-welcome" to LIFECYCLE,
                "account-welcome-admin" to LIFECYCLE,
                "account-welcome-master" to LIFECYCLE,
                "account-deletion-confirmed" to LIFECYCLE,
                "account-deletion-confirmed-admin" to LIFECYCLE,
                "data-export-ready" to LIFECYCLE,
                "data-export-ready-admin" to LIFECYCLE,
                // 2026-05-22 Phase C+ part 3: admin-unique workflow emails
                "audit-export-ready-admin" to LIFECYCLE,
                "salon-export-ready-admin" to LIFECYCLE,
                "moderation-queue-pending-admin" to LIFECYCLE,
                "security-incident-admin" to SECURITY,
                "admin-role-granted-admin" to SECURITY,
                // Phase F: staff invite onboarding — temp password in body, sensitive.
                "staff-invite-admin" to SECURITY,
                "staff-invite-support" to SECURITY,
                // Phase C+ part 4: caller-integration sweep — campaign review,
                // master payout settings, payout batch summary.
                "campaign-review-approved-admin" to LIFECYCLE,
                "campaign-review-rejected-admin" to LIFECYCLE,
                "payout-settings-verified-master" to LIFECYCLE,
                "payout-settings-rejected-master" to LIFECYCLE,
                "payout-batch-complete-admin" to LIFECYCLE,
                // Phase D: support parity — 8 lifecycle clones + 5 unique.
                "password-changed-support" to SECURITY,
                "account-locked-support" to SECURITY,
                "new-device-login-support" to SECURITY,
                "email-add-verify-support" to OTP,
                "email-change-verify-support" to SECURITY,
                "email-change-alert-support" to SECURITY,
                "email-changed-confirmed-support" to LIFECYCLE,
                "email-reverted-support" to LIFECYCLE,
                "ticket-assigned-support" to LIFECYCLE,
                "ticket-new-urgent-support" to SECURITY,
                "ticket-customer-replied-support" to LIFECYCLE,
                "refund-failed-support" to SECURITY,
                "ticket-queue-digest-support" to LIFECYCLE,
                // BOOKING: anything tied to a specific booking
                "booking-created" to BOOKING,
                "booking-confirmed" to BOOKING,
                "booking-cancelled" to BOOKING,
                "booking-cancelled-master" to BOOKING, // 2026-05-22 master split
                "booking-completed" to BOOKING,
                "booking-rescheduled" to BOOKING,
                "booking-rescheduled-master" to BOOKING, // 2026-05-22 master split
                "booking-no-show" to BOOKING,
                "booking-reassigned" to BOOKING,
                "reminder-24h" to BOOKING,
                // 2026-05-22 split: master gets dark-theme variant routed via
                // NotificationContentBuilder. Same purpose (booking reminder).
                "reminder-24h-master" to BOOKING,
                "aftercare-instructions" to BOOKING,
                "abandoned-booking-recovery" to BOOKING,
                // RECEIPT: 54-ФЗ fiscal documents
                "payment-receipt" to RECEIPT,
                "refund-receipt" to RECEIPT,
                "tip-receipt" to RECEIPT,
                // ENGAGEMENT: cross-cutting activity / digest
                "review-created" to ENGAGEMENT,
                "daily-summary" to ENGAGEMENT,
                "recurring-series-created" to ENGAGEMENT,
                "recurring-series-cancelled" to ENGAGEMENT,
                "waitlist-slot-available" to ENGAGEMENT,
                "rebook-reminder" to RETENTION, // Batch 3 win-back — marketing-gated re-engagement (38-ФЗ)

                // GIFT_CARD_RECIPIENT: special — recipient is NOT a Qleex account holder
                "gift-card-activated" to GIFT_CARD_RECIPIENT,
                // MARKETING: admin marketing-stream campaigns (PR-§11.5)
                "campaign-body" to MARKETING,
            )

            fun forTemplate(template: String): PurposeCategory =
                TEMPLATE_CATEGORIES[template]
                    ?: error(
                        "Template '$template' has no PurposeCategory mapping. Add it to " +
                            "EmailTemplateRenderer.PurposeCategory.TEMPLATE_CATEGORIES so the " +
                            "152-ФЗ purpose disclosure can be auto-injected.",
                    )

            internal fun knownTemplates(): Set<String> = TEMPLATE_CATEGORIES.keys
        }
    }

    companion object {
        /**
         * The eight compliance headers `EmailTemplateRenderer.render` always populates. Mirrored
         * by `OutgoingEmail.requireCompleteHeaders()`; the test suite guards the lock-step.
         */
        val REQUIRED_HEADERS: Set<String> = setOf(
            "List-Unsubscribe",
            "List-Unsubscribe-Post",
            "Auto-Submitted",
            "X-Auto-Response-Suppress",
            "Precedence",
            "Message-ID",
            "X-Qleex-Template",
            "X-Qleex-Locale",
        )
    }

    /**
     * Bundle of inputs for [render]. A data class rather than positional args because the model
     * grew past the comfortable arg count and several call-sites pre-build a partial input
     * object incrementally.
     */
    data class RenderInput(
        val template: String,
        val locale: Locale,
        val deliveryId: UUID,
        val unsubscribeUrl: String,
        val model: Map<String, Any?>,
        val previewArgs: Array<Any>? = null,
        // Default = AUTO_REPLIED (RFC 3834): the dominant surface is user-action-triggered
        // (booking, OTP, password-reset, magic-link, receipt). Scheduler-driven jobs that
        // run without a user action (rebook reminder, daily summary, fee_promotion_t7)
        // override to AUTO_GENERATED. Marketing broadcasts would be AUTO_GENERATED too.
        val autoSubmittedKind: AutoSubmittedKind = AutoSubmittedKind.AUTO_REPLIED,
    ) {
        // Generated equals/hashCode would require array-aware logic; we don't compare these
        // and the JVM-default identity check is fine.
        @Suppress("ArrayInDataClass")
        override fun equals(other: Any?): Boolean = this === other
        override fun hashCode(): Int = System.identityHashCode(this)
    }

    /**
     * RFC 3834 §5 enumeration. Wire values are case-sensitive and reproduced verbatim into
     * the `Auto-Submitted` header.
     */
    enum class AutoSubmittedKind(val headerValue: String) {
        /** Direct response to a user-initiated action (booking confirm, OTP, magic-link). */
        AUTO_REPLIED("auto-replied"),

        /** Periodic / scheduled message with no triggering user action (cron-like). */
        AUTO_GENERATED("auto-generated"),
    }
}
