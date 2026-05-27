package com.qleex.notifications.transport

import com.qleex.notifications.content.EmailEngineFlag
import com.qleex.notifications.content.EmailEngineProperties
import com.qleex.notifications.content.EmailTemplateRenderer
import com.qleex.notifications.content.LegalProperties
import com.qleex.notifications.delivery.DeliveryResult
import com.qleex.notifications.delivery.EmailDeliveryService
import com.qleex.notifications.transport.postbox.PostboxProperties
import io.micrometer.core.instrument.MeterRegistry
import org.springframework.stereotype.Component
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.UUID

/**
 * Phase C2.1 — extracted from LifecycleEmailService 1034-LoC monolith.
 *
 * Owns the shared template-render → OutgoingEmail-wrap → provider-send
 * pipeline that every lifecycle / security / transactional email goes
 * through. Extracting it as a standalone @Component lets future C2.x
 * cuts move per-domain method groups (security alerts, ticketing,
 * payouts, …) into focused handlers without each handler having to
 * own (or re-implement) the pipeline plumbing.
 *
 * Behavior is byte-for-byte identical to the prior private send() —
 * the same template render, the same TRANSACTIONAL_UNTRACKED config
 * set, the same base-model construction (legal footer + manage URL).
 */
@Component
class EmailSendPipeline(
    private val renderer: EmailTemplateRenderer,
    private val emailDeliveryService: EmailDeliveryService,
    private val legal: LegalProperties,
    private val postboxProperties: PostboxProperties,
    private val meterRegistry: MeterRegistry,
    // ADR 0012 — see EmailTemplateRenderer for the default-value rationale.
    private val engineFlag: EmailEngineFlag = EmailEngineFlag(EmailEngineProperties()),
) {
    /**
     * Exhaustive routing helper: pick `<base>-admin` / `<base>-support` /
     * `<base>` from a nullable [com.qleex.auth.StaffAudience]. The `when`
     * over `null + each enum value` is compiler-checked exhaustive — adding
     * a future `StaffAudience.FINANCE` will fail compilation at this single
     * site instead of silently routing through the previous `else -> base`
     * branch.
     */
    fun templateFor(base: String, audience: com.qleex.auth.StaffAudience?): String =
        when (audience) {
            com.qleex.auth.StaffAudience.ADMIN -> "$base-admin"
            com.qleex.auth.StaffAudience.SUPPORT -> "$base-support"
            null -> base
        }

    fun formatDateTime(instant: Instant, locale: Locale): String {
        val zone = ZoneId.of("Europe/Moscow")
        val dt = LocalDateTime.ofInstant(instant, zone)
        val pattern = if (locale.language == "en") "yyyy-MM-dd HH:mm 'MSK'" else "dd.MM.yyyy HH:mm 'МСК'"
        return dt.format(DateTimeFormatter.ofPattern(pattern, locale))
    }

    /**
     * Render + dispatch. The previous private LifecycleEmailService.send()
     * verbatim — see that file's KDoc for the metric / cardinality contract.
     */
    fun send(
        template: String,
        to: String,
        locale: Locale,
        eventType: String,
        extras: Map<String, Any?>,
    ): DeliveryResult {
        val deliveryId = UUID.randomUUID()
        val unsubscribeUrl = "https://qleex.com/legal/email-types#$template"
        val isRu = locale.language == "ru"

        val baseModel: MutableMap<String, Any?> = mutableMapOf(
            "manageUrl" to unsubscribeUrl,
            "manageLabel" to (if (isRu) "Об этом письме" else "About this email"),
            // `reasonForReceipt` is auto-injected by EmailTemplateRenderer from
            // footer.reason.<PurposeCategory.forTemplate(template).key> — PR-32 §7.1.
            "legalEntityName" to legal.entityName,
            "legalEntityInn" to legal.entityInn,
            "legalEntityOgrn" to legal.entityOgrn,
            "legalEntityAddress" to legal.entityAddress,
            "supportEmail" to legal.supportEmail,
            "privacyUrl" to "https://qleex.com/legal/privacy",
            "termsUrl" to "https://qleex.com/legal/terms",
        )
        baseModel.putAll(extras)

        val email = try {
            renderer.render(
                EmailTemplateRenderer.RenderInput(
                    template = template,
                    locale = locale,
                    deliveryId = deliveryId,
                    unsubscribeUrl = unsubscribeUrl,
                    model = baseModel,
                ),
            )
        } catch (e: Exception) {
            // ADR 0012 — extended with `engine` + `locale` tags to support per-engine
            // failure-rate dashboards during the MJML → react-email migration soak window.
            // Cardinality guard: keep `reason = e.javaClass.simpleName` (NOT message).
            meterRegistry.counter(
                "email.render.error",
                "template", template,
                "reason", e.javaClass.simpleName,
                "engine", engineFlag.resolve(template).name.lowercase(),
                "locale", locale.toLanguageTag(),
            ).increment()
            throw e
        }

        return emailDeliveryService.send(
            OutgoingEmail(
                deliveryId = deliveryId,
                to = to,
                from = "${postboxProperties.defaultFromName} <${postboxProperties.defaultFromAddress}>",
                replyTo = postboxProperties.replyToAddress,
                subject = email.subject,
                htmlBody = email.htmlBody,
                plainBody = email.plainBody,
                headers = email.headers,
                tags = mapOf(
                    "template" to template,
                    "deliveryId" to deliveryId.toString(),
                    "eventType" to eventType,
                ),
                configurationSet = ConfigurationSet.TRANSACTIONAL_UNTRACKED,
            ),
            eventType = eventType,
        )
    }
}
