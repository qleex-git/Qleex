package com.qleex.notifications.transport

import com.qleex.auth.magiclink.MagicLinkProperties
import com.qleex.notifications.content.EmailTemplateRenderer
import com.qleex.notifications.content.LegalProperties
import com.qleex.notifications.delivery.DeliveryResult
import com.qleex.notifications.delivery.EmailDeliveryService
import com.qleex.notifications.transport.postbox.PostboxProperties
import org.springframework.stereotype.Service
import java.util.Locale
import java.util.UUID

/**
 * Sends the passwordless `magic-link-login` email.
 *
 * Like OTP, magic-link is **sensitive** and hardcodes
 * [ConfigurationSet.TRANSACTIONAL_UNTRACKED] regardless of the user's ANALYTICS
 * consent: an Open/Click event on a sign-in link would log a per-user auth trail
 * in the Postbox dashboard, and tracking adds no product value (the user always
 * opens it to sign in). The link itself carries the credential, so it is never
 * logged here — only the recipient + template tag are.
 *
 * Mirrors [OtpEmailService]. The template uses model vars (`heading`/`intro`/
 * `ctaLabel`/`ttlText`/`requesterContext`) rather than i18n message keys, so they
 * are supplied here, localised RU/EN. The TTL minutes are derived from
 * [MagicLinkProperties] so the copy never drifts from the configured lifetime.
 */
@Service
class MagicLinkEmailService(
    private val renderer: EmailTemplateRenderer,
    private val emailDeliveryService: EmailDeliveryService,
    private val legal: LegalProperties,
    private val postboxProperties: PostboxProperties,
    private val magicLinkProperties: MagicLinkProperties,
) {
    /**
     * @param loginUrl the full frontend magic-link URL (fragment token) — the credential.
     * @param requesterContext optional human device/location hint for the "requested from" line.
     */
    fun sendMagicLink(
        to: String,
        loginUrl: String,
        requesterContext: String? = null,
        locale: Locale = Locale.forLanguageTag("ru"),
        master: Boolean = false,
    ): DeliveryResult {
        val deliveryId = UUID.randomUUID()
        val en = locale.language == "en"
        val unsubscribeUrl = "https://qleex.com/legal/email-types#magic-link"
        val ttlMinutes = magicLinkProperties.ttlSeconds / 60
        // master.qleex.com magic-links get the brand-distinct master variant.
        val requestedTemplate = if (master) "$TEMPLATE-master" else TEMPLATE

        fun renderWith(tpl: String) = renderer.render(
            EmailTemplateRenderer.RenderInput(
                template = tpl,
                locale = locale,
                deliveryId = deliveryId,
                unsubscribeUrl = unsubscribeUrl,
                model = mapOf(
                    "heading" to if (en) "Sign in to Qleex" else "Войти в Qleex",
                    "intro" to if (en) {
                        "Tap the button to sign in. Don't share this link with anyone."
                    } else {
                        "Нажмите кнопку, чтобы войти. Никому не показывайте ссылку."
                    },
                    "loginUrl" to loginUrl,
                    "ctaLabel" to if (en) "Sign in" else "Войти",
                    "ttlText" to if (en) {
                        "The link is valid for $ttlMinutes minutes."
                    } else {
                        "Ссылка действует $ttlMinutes минут."
                    },
                    // Always present (template renders it unconditionally); empty when unknown.
                    "requesterContext" to (requesterContext ?: ""),
                    "manageUrl" to unsubscribeUrl,
                    "manageLabel" to if (en) "About this email" else "Об этом письме",
                    "legalEntityName" to legal.entityName,
                    "legalEntityInn" to legal.entityInn,
                    "legalEntityOgrn" to legal.entityOgrn,
            "legalEntityOgrnLabel" to legal.entityOgrnLabel,
                    "legalEntityAddress" to legal.entityAddress,
                    "supportEmail" to legal.supportEmail,
                    "privacyUrl" to "https://qleex.com/legal/privacy",
                    "termsUrl" to "https://qleex.com/legal/terms",
                ),
            ),
        )

        // Degrade to the base template on any render failure of the brand variant
        // (missing i18n key / deploy-ordering gap where variant HTML lands in a later
        // image than this routing code) — a render gap must never 500 master sign-in.
        // Mirrors OtpEmailService's degrade-to-base. The base template is always present.
        var template = requestedTemplate
        val email = try {
            renderWith(requestedTemplate)
        } catch (e: Exception) {
            if (requestedTemplate == TEMPLATE) throw e
            template = TEMPLATE
            renderWith(TEMPLATE)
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
                tags = mapOf("template" to template, "deliveryId" to deliveryId.toString()),
                // Sensitive — never track regardless of ANALYTICS consent (same as OTP).
                configurationSet = ConfigurationSet.TRANSACTIONAL_UNTRACKED,
            ),
            eventType = EVENT_TYPE,
        )
    }

    private companion object {
        const val TEMPLATE = "magic-link-login"
        const val EVENT_TYPE = "MAGIC_LINK"
    }
}
