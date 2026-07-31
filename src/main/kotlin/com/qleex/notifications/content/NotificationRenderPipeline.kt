package com.qleex.notifications.content

import com.qleex.notifications.transport.EmailAttachment
import com.qleex.payments.PaymentsFeatureFlag
import org.springframework.stereotype.Component
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.UUID

/**
 * Phase C3.1 — extracted from NotificationContentBuilder 1004-LoC monolith.
 *
 * Owns the shared per-template model construction + render dispatch +
 * timezone-aware date formatting that every `build*Email()` method
 * funnels through. Extracting it as a standalone @Component lets future
 * C3.x cuts move per-domain builders (aftercare, recurring-series,
 * reschedule, daily-summary, abandoned-booking, reassigned, …) into
 * focused classes that each depend on this pipeline without
 * re-implementing the legal-footer + payments-flag + CTA plumbing.
 *
 * Mirrors the C2.1 EmailSendPipeline pattern (LifecycleEmailService
 * split) for cross-class consistency.
 */
@Component
class NotificationRenderPipeline(
    private val renderer: EmailTemplateRenderer,
    private val legal: LegalProperties,
    private val paymentsFeatureFlag: PaymentsFeatureFlag,
) {

    /**
     * Render a transactional email through the EmailTemplateRenderer with
     * the canonical model shape: heading + intro + CTA + paymentsEnabled
     * flag + the legal-footer block + caller-supplied per-template extras.
     */
    fun renderTransactional(
        template: String,
        locale: Locale,
        deliveryId: UUID,
        unsubscribeUrl: String,
        heading: String,
        intro: String,
        cta: DeepLinkBuilder.EmailCta?,
        extras: Map<String, Any?>,
        autoSubmittedKind: EmailTemplateRenderer.AutoSubmittedKind =
            EmailTemplateRenderer.AutoSubmittedKind.AUTO_REPLIED,
        // PR-19 — propagate attachments from caller (currently only
        // booking-confirmed for the .ics calendar invite). Empty list is
        // the default for everything else; PostboxRawMessageBuilder
        // switches to multipart/mixed only when the list is non-empty.
        attachments: List<EmailAttachment> = emptyList(),
    ): EmailContent {
        val model: MutableMap<String, Any?> = mutableMapOf(
            "heading" to heading,
            "intro" to intro,
            "ctaUrl" to (cta?.url ?: ""),
            "ctaLabel" to (cta?.label ?: ""),

            // Booking templates branch their payment-info block on this flag. When payments
            // are enabled the email shows "оплачено / refund-ready"; when disabled (Offline
            // Settlement Mode v1.3.0) it shows "оплата на месте". Threaded into the model so
            // any template can opt in via th:if without re-checking the flag in Kotlin.
            "paymentsEnabled" to paymentsFeatureFlag.isEnabled,

            // Footer (rendered by `_partials/legal_footer.mjml`)
            "manageUrl" to unsubscribeUrl,
            // Locale-correct unsubscribe-footer label. Was hardcoded RU, which shipped a
            // Russian "Настроить уведомления" label to every English-locale recipient.
            "manageLabel" to if (locale.language == "en") "Manage notifications" else "Настроить уведомления",
            // `reasonForReceipt` auto-injected by EmailTemplateRenderer from
            // footer.reason.<PurposeCategory>; per-template (booking/engagement)
            // category mapping lives in PurposeCategory.TEMPLATE_CATEGORIES.
            // PR-32 §7.1.
            "legalEntityName" to legal.entityName,
            "legalEntityInn" to legal.entityInn,
            "legalEntityOgrn" to legal.entityOgrn,
            "legalEntityOgrnLabel" to legal.entityOgrnLabel,
            "legalEntityAddress" to legal.entityAddress,
            "supportEmail" to legal.supportEmail,
            "privacyUrl" to "https://qleex.com/legal/privacy",
            "termsUrl" to "https://qleex.com/legal/terms",
        )
        extras.forEach { (k, v) -> model[k] = v }

        val rendered = renderer.render(
            EmailTemplateRenderer.RenderInput(
                template = template,
                locale = locale,
                deliveryId = deliveryId,
                unsubscribeUrl = unsubscribeUrl,
                model = model,
                autoSubmittedKind = autoSubmittedKind,
            ),
        )
        // PR-19 — graft attachments onto the renderer output. The renderer
        // produces just the headers/body; the builder owns the attachment
        // policy (which template gets what attachment).
        return if (attachments.isEmpty()) rendered else rendered.copy(attachments = attachments)
    }

    /**
     * Format an Instant in a master's IANA timezone. Booking notifications
     * carry the master's `timezone` string from the booking row; an invalid
     * value falls back to UTC so a bad row never blocks the email render.
     *
     * Distinct from LifecycleEmailService.EmailSendPipeline.formatDateTime
     * (which takes a Locale and hardcodes Europe/Moscow) — booking events
     * need per-master timezone resolution, security/transactional events
     * are anchored to the operator's TZ.
     */
    fun formatDateTime(instant: Instant, timezone: String): String {
        val zone = try {
            ZoneId.of(timezone)
        } catch (_: Exception) {
            ZoneId.of("UTC")
        }
        return instant.atZone(zone).format(DATE_TIME_FORMATTER)
    }

    companion object {
        private val DATE_TIME_FORMATTER: DateTimeFormatter =
            DateTimeFormatter.ofPattern("dd.MM.yyyy HH:mm")
    }
}
