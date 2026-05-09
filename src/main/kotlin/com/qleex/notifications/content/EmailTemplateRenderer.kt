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
 *  - The HTML body is the build-time-compiled MJML output from `templates/email/<name>.html`.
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
        val ctx = Context(locale).apply { setVariables(input.model) }

        val subject = emailMessageSource.getMessage("$template.subject", null, locale)
        val previewText = emailMessageSource.getMessage(
            "$template.preview",
            input.previewArgs,
            locale,
        )

        // Inject the resolved subject / preview INTO the template context so the MJML output
        // (which references `${subject}` and `${previewText}` in <mj-title> / <mj-preview>)
        // substitutes correctly. The model the caller passed wins on any key clash; subject /
        // preview are renderer-owned.
        ctx.setVariable("subject", subject)
        ctx.setVariable("previewText", previewText)

        val htmlBody = emailTemplateEngine.process("email/$template", ctx)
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
