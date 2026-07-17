package com.qleex.notifications.admin

import com.qleex.common.exception.BusinessRuleException
import com.qleex.common.exception.NotFoundException
import com.qleex.notifications.content.EmailTemplateRenderer
import com.qleex.notifications.delivery.DeliveryResult
import com.qleex.notifications.delivery.EmailDeliveryService
import com.qleex.notifications.transport.ConfigurationSetPicker
import com.qleex.notifications.transport.EmailFeatureFlag
import com.qleex.notifications.transport.OutgoingEmail
import com.qleex.notifications.transport.postbox.PostboxProperties
import com.qleex.notifications.unsubscribe.UnsubscribeTokenService
import com.qleex.retention.enums.SuppressionCategory
import com.qleex.users.enums.AuthProvider
import com.qleex.users.enums.Language
import com.qleex.users.repository.UserAuthIdentityRepository
import com.qleex.users.repository.UserRepository
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import java.util.Locale
import java.util.UUID

/**
 * PR-26 §13.7 — operator-initiated send-from-template. The controller is a
 * thin transport layer; this service does the orchestration:
 *
 *   1. Gate-check via [EmailFeatureFlag] (`AD_HOC` category) so the
 *      operator tool obeys the same staged-rollout matrix as event-driven
 *      sends — staging environments with empty `enabled-categories`
 *      reject the send instead of routing real mail.
 *   2. Reject denylisted templates ([UNSAFE_TEMPLATES_FOR_AD_HOC]) — any
 *      template that uses Thymeleaf's `th:utext` on operator-controlled
 *      model variables can be turned into a phishing payload (PR-26
 *      review-fix HIGH-1).
 *   3. Resolve recipient + verified email identity.
 *   4. Pick the configuration set per ANALYTICS consent (Invariant 1).
 *   5. Render the template (Invariant 3 — eight compliance headers).
 *   6. Hand off to [EmailDeliveryService.send] (kill-switch + suppression
 *      gates apply; same path as event-driven sends).
 *
 * Extracted into a service per the ArchUnit rule "controllers must not
 * depend on repositories" — and because the orchestration is worth a
 * focused unit test independent of the HTTP layer.
 *
 * No `@Transactional` boundary on `sendFromTemplate`: the two repository
 * calls each open their own transaction-per-call, the email identity's
 * `providerUserId` and the user's `preferredLanguage` are EAGER fields
 * (no LAZY navigation needed at render time), and we deliberately do NOT
 * want to hold a HikariCP connection across the synchronous Postbox HTTP
 * call. PR-26 review-fix MED-2 — earlier draft used
 * `@Transactional(readOnly=true)` which would have held the connection
 * for the full provider round-trip (often hundreds of milliseconds).
 * Same shape as [com.qleex.masters.FeePromotionExpiryScheduler.sendFeePromotionEmail].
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
    private val emailFeatureFlag: EmailFeatureFlag,
    private val appUrlProperties: com.qleex.common.config.AppUrlProperties,
) {
    private val log = LoggerFactory.getLogger(EmailAdHocSendService::class.java)

    /**
     * @return [SendOutcome] carrying the [DeliveryResult] from the underlying
     *   provider plus the synthesised [deliveryId] (echoed to the operator
     *   so they can correlate with the Postbox dashboard).
     * @throws NotFoundException recipient user does not exist.
     * @throws BusinessRuleException recipient has no verified EMAIL identity
     *   (cannot ad-hoc to a phone-only user without going through email-add
     *   first; surfaces as 409 — same shape as other gating exceptions),
     *   OR the requested template is denylisted, OR the AD_HOC feature
     *   flag is off.
     */
    fun sendFromTemplate(
        templateId: String,
        recipientUserId: UUID,
        model: Map<String, Any?>,
        localeOverride: Locale? = null,
    ): SendOutcome {
        // Staged-rollout gate: same matrix as every event-driven send
        // (Invariant — no email send-path bypasses the cutover flag).
        if (!emailFeatureFlag.isEnabledFor(EmailFeatureFlag.SyntheticEmailCategory.AD_HOC)) {
            throw BusinessRuleException(
                "Ad-hoc email send is disabled in this environment " +
                    "(set app.email.feature.enabled-categories to include AD_HOC or ALL)",
            )
        }

        // Phishing-payload gate: operator-controlled JSON values flow
        // through Thymeleaf, which escapes via `[[${var}]]` BUT renders
        // raw via `[(${var})]` and `th:utext`. Templates that use the raw
        // form on a model variable (e.g. gift-card-activated's
        // personalMessage) become a phishing surface when paired with
        // operator-supplied model — an operator can inject a forged
        // unsubscribe link / fake CTA / tracking pixel. Until each such
        // template has explicit sanitization at render time, the safest
        // mitigation is a denylist at this gate.
        if (templateId in UNSAFE_TEMPLATES_FOR_AD_HOC) {
            throw BusinessRuleException(
                "Template '$templateId' is not safe for ad-hoc send " +
                    "(uses th:utext on operator-controlled model variable). " +
                    "Use the standard event-driven flow instead.",
            )
        }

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
        val unsubscribeUrl = appUrlProperties.clientUrl("/api/v1/public/notifications/unsubscribe?token=") +
            unsubscribeTokenService.issue(recipientUserId, SuppressionCategory.REBOOK_REMINDERS)

        // Render. Throws on missing i18n keys (template doesn't exist),
        // missing model variables, or Thymeleaf parse errors — all surface
        // as 500 through the global handler.
        val rendered = templateRenderer.render(
            EmailTemplateRenderer.RenderInput(
                template = templateId,
                locale = locale,
                deliveryId = deliveryId,
                unsubscribeUrl = unsubscribeUrl,
                model = model,
                // AUTO_GENERATED — operator-triggered isn't a perfect fit
                // for either RFC 3834 value, but AUTO_GENERATED is safer:
                // out-of-office responders treat both as no-reply, and
                // AUTO_REPLIED would invite reply-loops with user mailbox
                // auto-responders.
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
                // Marks every ad-hoc send so the per-template dashboards
                // can segregate ad-hoc from event-driven traffic — useful
                // when investigating a sender-reputation drop ("did our
                // ops tool just send 1000 manual emails?").
                "adHoc" to "true",
            ),
            configurationSet = configurationSet,
            attachments = rendered.attachments,
        )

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
            recipientEmail = emailIdentity.providerUserId,
            resolvedLocale = locale,
        )
    }

    /**
     * Outcome bundle for the controller. Deliberately does NOT carry the
     * full [com.qleex.users.entity.User] entity — that would silently
     * widen the PII surface this PR is trying to narrow (PR-26 review-fix
     * MED-1). Only the fields the controller actually needs are exposed.
     */
    data class SendOutcome(
        val deliveryId: UUID,
        val result: DeliveryResult,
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
         * PR-26 review-fix HIGH-1 — templates that render an operator-
         * controlled model variable through `th:utext` (raw HTML, no
         * escaping). Sending these via the ad-hoc tool with operator-
         * supplied model lets the operator inject arbitrary HTML into
         * the email body — phishing-payload surface.
         *
         * The standard event-driven flow controls these values from
         * trusted code paths (NotificationContentBuilder enforces the
         * shape of `personalMessage` etc.) so the templates remain safe
         * for their original use.
         *
         * Auditing rule when adding a template: `grep -l 'th:utext' src/main/resources/templates/email/`.
         * Any match goes here unless the `th:utext` references a
         * renderer-controlled value (subject, previewText, etc.) rather
         * than a model variable.
         */
        val UNSAFE_TEMPLATES_FOR_AD_HOC: Set<String> = setOf(
            // gift-card-activated.html line 383: <span th:utext="${personalMessage}">
            "gift-card-activated",
        )

        /**
         * Locale parser tolerant of the two forms the operator UI is likely
         * to send: bare language tag ("ru" / "en") and full IETF tag
         * ("ru-RU"). Falls back to RU on any unparseable input — same
         * default as [Language.RU] for consistency with the rest of the
         * email pipeline.
         *
         * PR-26 review-fix MED-4: explicit fall-through to RU instead of
         * silently producing whatever `Locale.forLanguageTag` returns for
         * an unrecognized tag (which is `Locale.ROOT` for unparseable +
         * `Locale("xx")` for tags the JVM accepts but no bundle exists for
         * — both surprising). The operator gets RU rendering for any tag
         * outside the supported set, which matches the broader pipeline's
         * RU-default behavior.
         */
        fun parseLocaleOrNull(raw: String?): Locale? {
            if (raw.isNullOrBlank()) return null
            return try {
                Language.fromTag(raw.lowercase()).toLocale()
            } catch (_: Exception) {
                Language.RU.toLocale()
            }
        }
    }
}
