package com.qleex.notifications.transport

import com.qleex.notifications.content.EmailTemplateRenderer
import com.qleex.notifications.content.LegalProperties
import com.qleex.notifications.delivery.DeliveryResult
import com.qleex.notifications.delivery.EmailDeliveryService
import com.qleex.notifications.transport.postbox.PostboxProperties
import org.springframework.stereotype.Service
import java.util.Locale
import java.util.UUID

/**
 * Sends OTP-code emails through the brand-aligned `otp-login` template + the new
 * EmailProvider transport. Replaces the previous `AuthService → EmailSender` direct path.
 *
 * OTP emails are deliberately untracked (`ConfigurationSet.TRANSACTIONAL_UNTRACKED`) — the
 * Postbox tracker pixel + click-rewrite would log per-user "user opened the OTP email"
 * events that are sensitive and arguably violate the user's expectation that the code
 * delivery is private. Tracking adds no product value here either: the user always opens
 * the email (otherwise they can't sign in). So the gate is hardcoded, not consent-driven.
 *
 * `unsubscribeUrl` is a non-functional placeholder for OTP emails — there is no concept of
 * "unsubscribing from sign-in codes" — but the renderer requires SOME URL for the
 * `List-Unsubscribe` header (top-tier hygiene). Points to a static page that explains the
 * email type.
 */
@Service
class OtpEmailService(
    private val renderer: EmailTemplateRenderer,
    private val emailDeliveryService: EmailDeliveryService,
    private val legal: LegalProperties,
    private val postboxProperties: PostboxProperties,
) {
    /**
     * Send a sign-in code email. `staff` toggles the subject line variant (security ops
     * channel uses `(staff)` suffix to keep operator inboxes filtered separately).
     */
    fun sendCode(
        to: String,
        code: String,
        locale: Locale = Locale.forLanguageTag("ru"),
        staff: Boolean = false,
        staffAudience: com.qleex.auth.StaffAudience? = null,
        master: Boolean = false,
    ): DeliveryResult {
        val deliveryId = UUID.randomUUID()
        val unsubscribeUrl = "https://qleex.com/legal/email-types#otp"

        // 2026-05-22 Phase C: staff OTPs route by sub-site Origin (admin vs
        // support) to render the matching auth-page brand treatment. When
        // staff=true but no audience hint (legacy callers / tests), default
        // to ADMIN — the utility-style template works as a safe fallback.
        // 2026-06: non-staff master logins (master.qleex.com) get their own
        // dark/gold `otp-login-master` so a master's sign-in code is visually
        // distinct from the client `otp-login` (identical templates previously
        // caused inbox confusion). Plain client keeps `otp-login`.
        val templateName = when {
            !staff && master -> "otp-login-master"
            !staff -> "otp-login"
            staffAudience == com.qleex.auth.StaffAudience.SUPPORT -> "otp-login-support"
            else -> "otp-login-admin"
        }
        val email = renderer.render(
            EmailTemplateRenderer.RenderInput(
                template = templateName,
                locale = locale,
                deliveryId = deliveryId,
                unsubscribeUrl = unsubscribeUrl,
                model = mapOf(
                    "code" to code,
                    "ttlText" to (if (locale.language == "en") "The code is valid for 5 minutes." else "Код действует 5 минут."),
                    "manageUrl" to unsubscribeUrl,
                    "manageLabel" to (if (locale.language == "en") "About this email" else "Об этом письме"),
                    // `reasonForReceipt` auto-injected by EmailTemplateRenderer
                    // (PurposeCategory.OTP → footer.reason.otp). PR-32 §7.1.
                    "legalEntityName" to legal.entityName,
                    "legalEntityInn" to legal.entityInn,
                    "legalEntityOgrn" to legal.entityOgrn,
                    "legalEntityAddress" to legal.entityAddress,
                    "supportEmail" to legal.supportEmail,
                    "privacyUrl" to "https://qleex.com/legal/privacy",
                    "termsUrl" to "https://qleex.com/legal/terms",
                ),
            ),
        )

        val subject = if (staff) "${email.subject} (staff)" else email.subject

        return emailDeliveryService.send(
            OutgoingEmail(
                deliveryId = deliveryId,
                to = to,
                from = "${postboxProperties.defaultFromName} <${postboxProperties.defaultFromAddress}>",
                replyTo = postboxProperties.replyToAddress,
                subject = subject,
                htmlBody = email.htmlBody,
                plainBody = email.plainBody,
                // `email.headers` already carries the correct X-Qleex-Template
                // value (set by EmailTemplateRenderer from `templateName`).
                // The earlier override hardcoded "otp-login" — that clobbered
                // the renderer's value so admin/support OTPs reported the
                // wrong template in headers AND Postbox tag metadata. Pass
                // through unmodified.
                headers = email.headers,
                tags = mapOf(
                    "template" to templateName,
                    "deliveryId" to deliveryId.toString(),
                    "staff" to staff.toString(),
                ),
                // OTP is sensitive — never track regardless of user's ANALYTICS consent.
                configurationSet = ConfigurationSet.TRANSACTIONAL_UNTRACKED,
            ),
            eventType = if (staff) "OTP_STAFF" else "OTP",
        )
    }
}
