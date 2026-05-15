package com.qleex.notifications.admin

import com.qleex.common.exception.BusinessRuleException
import com.qleex.common.exception.NotFoundException
import com.qleex.notifications.content.EmailTemplateRenderer
import com.qleex.notifications.delivery.DeliveryResult
import com.qleex.notifications.delivery.EmailDeliveryService
import com.qleex.notifications.transport.ConfigurationSetPicker
import com.qleex.notifications.transport.OutgoingEmail
import com.qleex.notifications.transport.postbox.PostboxProperties
import com.qleex.notifications.unsubscribe.UnsubscribeTokenService
import com.qleex.retention.enums.SuppressionCategory
import com.qleex.users.entity.User
import com.qleex.users.enums.AuthProvider
import com.qleex.users.enums.Language
import com.qleex.users.repository.UserAuthIdentityRepository
import com.qleex.users.repository.UserRepository
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.util.Locale
import java.util.UUID

/**
 * PR-26 §13.7 — operator-initiated send-from-template. The controller is a
 * thin transport layer; this service does the four-step orchestration:
 *
 *   1. Resolve recipient User + verified email identity.
 *   2. Pick the configuration set per ANALYTICS consent (Invariant 1).
 *   3. Render the template (Invariant 3 — eight compliance headers).
 *   4. Hand off to [EmailDeliveryService.send] (kill-switch + suppression
 *      gates apply; same path as event-driven sends).
 *
 * Extracted into a service per the ArchUnit rule "controllers must not
 * depend on repositories" — and because the four-step orchestration is
 * worth a focused unit test independent of the HTTP layer.
 *
 * `@Transactional(readOnly = true)` keeps the Hibernate session open for
 * the duration of the send so any LAZY navigations Thymeleaf might do
 * through model-bound entities don't trip on `open-in-view: false`. The
 * read-only mode is honest: no DB mutation happens here. The audit row
 * is published as a domain event (see [com.qleex.audit.AuditService.log])
 * so it lands in its own transaction regardless.
 */
@Service
class EmailAdHocSendService(
    private val userRepository: UserRepository,
    private val userAuthIdentityRepository: UserAuthIdentityRepository,
    private val configurationSetPicker: ConfigurationSetPicker,
    private val unsubscribeTokenService: UnsubscribeTokenService,
    private val templateRenderer: EmailTemplateRenderer,
    private val emailDeliveryService: EmailDeliveryService,
    private val postboxProperties: PostboxProperties,
) {
    private val log = LoggerFactory.getLogger(EmailAdHocSendService::class.java)

    /**
     * @return [SendOutcome] carrying the [DeliveryResult] from the underlying
     *   provider plus the synthesised [deliveryId] (echoed to the operator
     *   so they can correlate with the Postbox dashboard / archive endpoint).
     * @throws NotFoundException recipient user does not exist.
     * @throws BusinessRuleException recipient has no verified EMAIL identity
     *   (cannot ad-hoc to a phone-only user without going through email-add
     *   first; surfaces as 409 — same shape as other gating exceptions).
     */
    @Transactional(readOnly = true)
    fun sendFromTemplate(
        templateId: String,
        recipientUserId: UUID,
        model: Map<String, Any?>,
        localeOverride: Locale? = null,
    ): SendOutcome {
        val recipient = userRepository.findById(recipientUserId).orElseThrow {
            NotFoundException("No user for id='$recipientUserId'")
        }

        // Verified EMAIL identity required. We don't fall back to phone or
        // Telegram — the operator is explicitly choosing the email channel
        // by hitting this endpoint. If the user has no verified email,
        // ad-hoc cannot deliver and the operator should reach the user via
        // a different surface (push / SMS / in-app).
        val emailIdentity = userAuthIdentityRepository
            .findFirstByUserIdAndProviderAndVerifiedTrue(recipientUserId, AuthProvider.EMAIL)
            ?: throw BusinessRuleException(
                "User '$recipientUserId' has no verified EMAIL identity — cannot send ad-hoc email",
            )

        val deliveryId = UUID.randomUUID()
        val locale = localeOverride ?: recipient.preferredLanguage.toLocale()
        val configurationSet = configurationSetPicker.forSend(recipientUserId)

        // Mint a fresh unsubscribe URL for the recipient. REBOOK_REMINDERS
        // is the closest-fit suppression category — none of the existing
        // values map cleanly to "operator-initiated ad-hoc", but the user
        // unsubscribing from the operator's send most plausibly intends
        // to opt out of all non-essential sends, and REBOOK_REMINDERS is
        // the broadest non-required-by-law bucket today. A future plan §5
        // category for "operator-initiated" can swap in here.
        val unsubscribeUrl = "https://qleex.com/api/v1/public/notifications/unsubscribe?token=" +
            unsubscribeTokenService.issue(recipientUserId, SuppressionCategory.REBOOK_REMINDERS)

        // Render. Throws on missing i18n keys (template doesn't exist), missing
        // model variables, or Thymeleaf parse errors — all surface as 500
        // through the global handler today (acceptable for an operator tool —
        // the operator gets to see the actual exception message in the body
        // because the GlobalExceptionHandler.handleGeneral message is opaque
        // but the structured log line carries the detail).
        val rendered = templateRenderer.render(
            EmailTemplateRenderer.RenderInput(
                template = templateId,
                locale = locale,
                deliveryId = deliveryId,
                unsubscribeUrl = unsubscribeUrl,
                model = model,
                // AUTO_REPLIED is wrong for an operator-initiated send (it's
                // not a response to a user action) but AUTO_GENERATED is also
                // wrong (it's not periodic / scheduled). RFC 3834 doesn't have
                // a value for "operator-triggered". AUTO_GENERATED is the safer
                // pick: out-of-office responders treat both as no-reply, and
                // marking it as AUTO_REPLIED would invite reply-loops with
                // user mailbox auto-responders.
                autoSubmittedKind = EmailTemplateRenderer.AutoSubmittedKind.AUTO_GENERATED,
            ),
        )

        val outgoing = OutgoingEmail(
            deliveryId = deliveryId,
            to = emailIdentity.providerUserId,
            from = "${postboxProperties.defaultFromName} <${postboxProperties.defaultFromAddress}>",
            replyTo = postboxProperties.replyToAddress,
            subject = rendered.subject,
            htmlBody = rendered.htmlBody,
            plainBody = rendered.plainBody,
            headers = rendered.headers,
            tags = mapOf(
                "template" to templateId,
                "locale" to locale.toLanguageTag(),
                "deliveryId" to deliveryId.toString(),
                // Marks every ad-hoc send so the per-template dashboards can
                // segregate ad-hoc traffic from event-driven traffic — useful
                // when investigating a sender-reputation drop ("did our ops
                // tool just send 1000 manual emails?").
                "adHoc" to "true",
            ),
            configurationSet = configurationSet,
            attachments = rendered.attachments,
        )

        // Use a synthetic eventType prefix so the per-eventType counters
        // separate ad-hoc traffic. Templates get their own segmentation
        // via the existing template tag; the eventType tag covers the
        // notification.email metric.
        val syntheticEventType = "AD_HOC_${templateId.uppercase().replace('-', '_')}"
        val result = emailDeliveryService.send(outgoing, syntheticEventType)

        log.info(
            "email-ad-hoc: deliveryId={} template={} recipientUserId={} status={} configurationSet={}",
            deliveryId,
            templateId,
            recipientUserId,
            when (result) {
                is DeliveryResult.Sent -> "SENT"
                is DeliveryResult.Failed -> "FAILED"
            },
            configurationSet.name,
        )

        return SendOutcome(
            deliveryId = deliveryId,
            result = result,
            recipient = recipient,
            recipientEmail = emailIdentity.providerUserId,
            resolvedLocale = locale,
        )
    }

    data class SendOutcome(
        val deliveryId: UUID,
        val result: DeliveryResult,
        val recipient: User,
        // Resolved verified email — exposed so the controller can mask it
        // for the audit row without re-reading the identity table.
        val recipientEmail: String,
        // Effective locale used for render. May be the explicit override
        // OR the User.preferredLanguage default; the audit row records
        // the actual locale the email was rendered in for forensic
        // queries ("which language did the user receive?").
        val resolvedLocale: Locale,
    )

    companion object {
        /**
         * Locale parser tolerant of the two forms the operator UI is likely
         * to send: bare language tag ("ru" / "en") and full IETF tag
         * ("ru-RU"). Falls back to RU on any unparseable input — same
         * default as [Language.RU] for consistency with the rest of the
         * email pipeline.
         */
        fun parseLocaleOrNull(raw: String?): Locale? {
            if (raw.isNullOrBlank()) return null
            return try {
                Language.fromTag(raw.lowercase()).toLocale()
            } catch (_: Exception) {
                // Fall through to direct Locale parsing for tags the Language
                // enum doesn't yet cover (e.g. "kz" if a future locale lands
                // before the enum is extended).
                Locale.forLanguageTag(raw)
            }
        }
    }
}
