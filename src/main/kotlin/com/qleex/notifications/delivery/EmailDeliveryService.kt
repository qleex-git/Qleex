package com.qleex.notifications.delivery

import com.qleex.notifications.contact.PiiMasker
import com.qleex.notifications.enums.FailureClass
import com.qleex.notifications.transport.ConfigurationSet
import com.qleex.notifications.transport.EmailProvider
import com.qleex.notifications.transport.OutgoingEmail
import com.qleex.notifications.transport.SendStatus
import com.qleex.notifications.transport.postbox.PostboxProperties
import io.micrometer.core.instrument.MeterRegistry
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import java.util.UUID

/**
 * Thin facade over [EmailProvider] for the notification handlers. The provider returns a
 * fine-grained [SendStatus]; the handler still consumes the older [DeliveryResult] sealed
 * shape (Sent / Failed) used by SMS too. This service does the mapping + metric emission +
 * structured logging, leaving the handler to focus on orchestration (idempotency, retries,
 * preference checks).
 *
 * `notification.email{eventType,status}` keeps its prior tag set unchanged; the
 * provider-level `notification.email.template{template,locale,role,status}` counter (emitted
 * by `YandexPostboxEmailProvider`) is the rich variant for per-template dashboards.
 */
@Service
class EmailDeliveryService(
    private val emailProvider: EmailProvider,
    private val postboxProperties: PostboxProperties,
    private val suppressionService: com.qleex.notifications.EmailSuppressionService,
    private val meterRegistry: MeterRegistry,
    // PR-13 — defaulted-last for test-fixture compatibility (existing tests
    // construct this service positionally without the kill-switch / shadow
    // deps). When null both gates default to "always pass" so existing
    // behaviour is unchanged.
    private val templateKillSwitch: com.qleex.notifications.transport.EmailTemplateKillSwitch? = null,
    private val shadowSendProperties: com.qleex.notifications.transport.EmailShadowSendProperties? = null,
) {
    private val log = LoggerFactory.getLogger(EmailDeliveryService::class.java)

    /**
     * Send a fully-built [OutgoingEmail]. Caller is responsible for populating the eight
     * compliance headers (see `EmailTemplateRenderer.REQUIRED_HEADERS`); the provider's
     * `requireCompleteHeaders` runtime guard fails-fast if any are missing.
     */
    fun send(email: OutgoingEmail, eventType: String): DeliveryResult {
        val template = email.tags["template"]

        // PR-13 plan §13.9 — per-template kill-switch. Cheaper than the
        // suppression PK lookup so it runs first; flagged-off templates
        // short-circuit even when the recipient is non-suppressed.
        // Default-true means absent config = enabled (new templates work
        // without a config flip). Returns PERMANENT — a kill-switched
        // template's send isn't worth retrying.
        //
        // Ordering note: kill-switch deliberately wins over the suppression
        // check below. When BOTH would block, the metric records
        // `template_killed` not `suppressed_local`. Acceptable trade-off:
        // operator who flipped the kill-switch already knows the template is
        // off; for the dual-block case the suppression state of an
        // individual recipient is less interesting than the global stop.
        // Don't reorder — restore-from-suppression after a kill-switch lift
        // is rare; turning shadow-mirror PII off when a template is killed
        // is more important.
        if (templateKillSwitch?.isTemplateEnabled(template) == false) {
            log.info("Email kill-switched at template level: template={}, eventType={}", template, eventType)
            meterRegistry.counter(
                "notification.email.template_killed",
                "template", template ?: "unknown",
                "eventType", eventType,
            ).increment()
            return DeliveryResult.Failed(FailureClass.PERMANENT, "template kill-switched")
        }

        // Audit-2026-05-09 Phase 7 part 2: account-level suppression check —
        // Postbox does not maintain its own suppression list (verified per
        // `yandex.cloud/ru/docs/postbox/operations/`). Without this gate, a hard
        // bounce or complaint event has no follow-up effect on subsequent sends
        // to the same address, and our sender reputation degrades each repeat.
        // The suppressionService PK lookup is sub-ms; the cost is acceptable
        // before every send. Returning PERMANENT (not RATE_LIMITED) bypasses
        // the retry queue — a suppressed address will not be salvaged by waiting.
        if (suppressionService.isSuppressed(email.to)) {
            val maskedRecipient = PiiMasker.maskEmail(email.to)
            log.info("Email suppressed (pre-send): to={}, eventType={}", maskedRecipient, eventType)
            meterRegistry.counter("notification.email", "eventType", eventType, "status", "suppressed_local").increment()
            return DeliveryResult.Failed(FailureClass.PERMANENT, "recipient on local suppression list")
        }

        val result = emailProvider.send(email)

        // PR-13 plan §13.8 — shadow-send. Mirror the rendered email to the
        // operator-owned sink mailbox ONLY when the real send succeeded.
        // PR-13 review-fix BLOCKER: gating on SENT prevents the mirror from
        // routing PII to the ops sink for paths the production send already
        // told us NOT to deliver — REJECTED_SUPPRESSED (recipient on our
        // suppression list — secondary disclosure under 152-ФЗ with no
        // separate legal basis), REJECTED_VALIDATION (MIME malformed —
        // nothing to QA), PERMANENT_PROVIDER (config drift), RATE_LIMITED /
        // TRANSIENT (a retry will re-trigger the gate when it succeeds).
        // Best-effort: a failed mirror NEVER affects the production result.
        if (result.status == SendStatus.SENT) {
            maybeShadowSend(email, eventType, template)
        }

        // Audit-2026-05-09 follow-up: recipient address is PII (152-ФЗ); plain
        // logging at warn/error level pushes it into Sentry events + log
        // aggregator. PiiMasker.maskEmail keeps debug value (first letter +
        // domain) for correlation without re-identifying. Same masking pattern
        // as AuthService.maskIdentifier on the audit log path.
        val maskedRecipient = PiiMasker.maskEmail(email.to)
        return when (result.status) {
            SendStatus.SENT -> {
                meterRegistry.counter("notification.email", "eventType", eventType, "status", "sent").increment()
                DeliveryResult.Sent(providerMessageId = result.providerMessageId)
            }
            SendStatus.REJECTED_VALIDATION -> {
                log.warn("Email validation rejected: to={}, eventType={}, code={}, msg={}", maskedRecipient, eventType, result.errorCode, result.errorMessage)
                meterRegistry.counter("notification.email", "eventType", eventType, "status", "failed").increment()
                DeliveryResult.Failed(FailureClass.INVALID_RECIPIENT, result.errorMessage ?: "validation rejected")
            }
            SendStatus.REJECTED_SUPPRESSED -> {
                log.warn("Email recipient suppressed: to={}, eventType={}, msg={}", maskedRecipient, eventType, result.errorMessage)
                meterRegistry.counter("notification.email", "eventType", eventType, "status", "failed").increment()
                DeliveryResult.Failed(FailureClass.PERMANENT, result.errorMessage ?: "recipient suppressed")
            }
            SendStatus.RATE_LIMITED -> {
                log.warn("Email rate-limited: to={}, eventType={}", maskedRecipient, eventType)
                meterRegistry.counter("notification.email", "eventType", eventType, "status", "failed").increment()
                DeliveryResult.Failed(FailureClass.RATE_LIMITED, result.errorMessage ?: "rate limited")
            }
            SendStatus.PERMANENT_PROVIDER -> {
                log.error("Email provider permanent error (config drift / IAM / paused): to={}, eventType={}, code={}, msg={}", maskedRecipient, eventType, result.errorCode, result.errorMessage)
                meterRegistry.counter("notification.email", "eventType", eventType, "status", "failed").increment()
                DeliveryResult.Failed(FailureClass.PERMANENT, result.errorMessage ?: "provider permanent failure")
            }
            SendStatus.TRANSIENT -> {
                log.warn("Email transient failure (will be retried): to={}, eventType={}, code={}, msg={}", maskedRecipient, eventType, result.errorCode, result.errorMessage)
                meterRegistry.counter("notification.email", "eventType", eventType, "status", "failed").increment()
                DeliveryResult.Failed(FailureClass.TRANSIENT, result.errorMessage ?: "transient")
            }
        }
    }

    /**
     * PR-13 plan §13.8 — fire a mirrored copy to the operator-owned sink
     * mailbox when shadow-send is on for this template. Best-effort: any
     * exception is swallowed + counted; the production result returned by
     * [send] is unaffected. The mirror reuses the same rendered MIME so
     * what ops sees is byte-identical to what the real recipient got
     * (modulo `to` + the `X-Qleex-Shadow` marker header that lets a
     * Yandex Mail filter route the mirror to the right Slack channel).
     */
    private fun maybeShadowSend(original: OutgoingEmail, eventType: String, template: String?) {
        val props = shadowSendProperties ?: return
        if (!props.shouldShadow(template)) return
        try {
            // Copy via data class so we don't mutate the caller's email; new
            // deliveryId so the shadow has its own dedup identity (Postbox
            // would otherwise reject the second send as duplicate); fresh
            // Message-ID so RFC 5321 globally-unique invariant holds and the
            // sink mailbox doesn't dedup the mirror against the original
            // (PR-13 review-fix HIGH); X-Qleex-Shadow=1 marker header lets a
            // Yandex Mail filter route the mirror to a Slack channel; a
            // tags["shadow"]=true tag lets the provider's per-template
            // counter skip the mirror so dashboards/alerts don't count
            // shadow sends as production traffic (PR-13 review-fix HIGH).
            val shadowDeliveryId = UUID.randomUUID()
            val shadow = original.copy(
                deliveryId = shadowDeliveryId,
                to = props.sinkRecipient,
                headers = original.headers + mapOf(
                    "X-Qleex-Shadow" to "1",
                    "Message-ID" to "<shadow-$shadowDeliveryId@qleex.com>",
                    // Distinct anti-threading id so the shadow mirror never threads
                    // with the production copy (own unique id, not the original's).
                    "X-Entity-Ref-ID" to shadowDeliveryId.toString(),
                ),
                tags = original.tags + mapOf("shadow" to "true"),
            )
            emailProvider.send(shadow)
            meterRegistry.counter(
                "notification.email.shadow_send",
                "template", template ?: "unknown",
                "result", "sent",
            ).increment()
        } catch (e: Exception) {
            log.warn("Shadow-send failed for template={} eventType={}: {}", template, eventType, e.message)
            meterRegistry.counter(
                "notification.email.shadow_send",
                "template", template ?: "unknown",
                "result", "error",
            ).increment()
        }
    }

    /**
     * Legacy ad-hoc overload — DO NOT USE for new call-sites.
     *
     * Hard-codes [ConfigurationSet.TRANSACTIONAL_UNTRACKED] (via [retrySend]) so it
     * **silently bypasses the per-recipient ANALYTICS consent gate** that the
     * canonical `send(OutgoingEmail, eventType)` path enforces in callers like
     * `BookingEmailSmsNotificationHandler.sendVia`. Today the hard-coded UNTRACKED
     * is safe (no tracking is the conservative choice), but the missing consent
     * decision is a contract gap (email-templating invariant 1 expects callers to
     * make the gate explicit). A future PR copying this pattern but flipping to
     * TRACKED would silently leak Open/Click events to consent-OFF users.
     *
     * Audit-2026-05-09 finding B4. The remaining caller [retrySend] (background
     * retry, no live consent context) is the only legitimate user; mark this
     * @Deprecated to surface a compile-time warning on any new caller that finds
     * its way in.
     */
    @Deprecated(
        message = "Build OutgoingEmail explicitly with ConfigurationSet picked from " +
            "ConsentService.getEffectiveAnalyticsMode(userId, null). See " +
            "FeePromotionExpiryScheduler.sendFeePromotionEmail for the canonical " +
            "ad-hoc shape; BookingEmailSmsNotificationHandler.sendVia for the " +
            "templated shape.",
        replaceWith = ReplaceWith("send(OutgoingEmail(...), eventType)"),
    )
    fun send(
        to: String,
        subject: String,
        htmlBody: String,
        plainBody: String,
        eventType: String,
    ): DeliveryResult = retrySend(
        deliveryId = UUID.randomUUID(),
        recipient = to,
        subject = subject,
        htmlBody = htmlBody,
        plainBody = plainBody,
        eventType = eventType,
    )

    /**
     * Retry-friendly overload: rebuilds an [OutgoingEmail] from a persisted delivery row
     * (subject + htmlBody + plainBody captured at first send for replay) plus the eight
     * compliance headers + envelope sourced from `PostboxProperties` defaults.
     *
     * The original render-time `unsubscribeUrl` survives baked into `htmlBody` (the visible
     * footer link); the `List-Unsubscribe` header value is regenerated to the same URL via
     * the persisted body, but if that's awkward we fall back to a recipient-agnostic mailto.
     * Configuration set defaults to `TRANSACTIONAL_UNTRACKED` because we do not know the
     * recipient's current ANALYTICS consent at retry time and want to err on the side of NOT
     * tracking — a reasonable v1 trade.
     */
    fun retrySend(
        deliveryId: UUID,
        recipient: String,
        subject: String,
        htmlBody: String,
        plainBody: String,
        eventType: String,
        template: String = templateFromEventType(eventType),
    ): DeliveryResult {
        val outgoing = OutgoingEmail(
            deliveryId = deliveryId,
            to = recipient,
            from = "${postboxProperties.defaultFromName} <${postboxProperties.defaultFromAddress}>",
            replyTo = postboxProperties.replyToAddress,
            subject = subject,
            htmlBody = htmlBody,
            plainBody = plainBody,
            headers = retryDefaultHeaders(deliveryId, template),
            // locale=ru: the retry path re-renders in RU (the default send locale at
            // retry time); carry it so retried traffic doesn't bucket as locale=unknown.
            tags = mapOf("template" to template, "deliveryId" to deliveryId.toString(), "retry" to "true", "locale" to "ru"),
            configurationSet = ConfigurationSet.TRANSACTIONAL_UNTRACKED,
        )
        return send(outgoing, eventType)
    }

    private fun retryDefaultHeaders(deliveryId: UUID, template: String): Map<String, String> {
        // Mailto-only `List-Unsubscribe` because we don't have access to the original signed
        // unsubscribe URL at retry time without re-issuing it (which would double-publish a
        // token). The mailto form satisfies RFC 2369; Gmail / Yandex Mail still surface the
        // inbox-level Unsubscribe button when both forms are present, but on retry we accept
        // the mailto-only fallback.
        val mailto = "<mailto:unsubscribe@qleex.com?subject=Unsubscribe%20$template>"
        // Fresh id PER retry attempt — `deliveryId` is stable across retries, so
        // reusing it would make a retry-of-retry collapse under the previous
        // retry in Gmail (and reuse the same Message-ID, an RFC 5322 violation).
        // deliveryId stays embedded in Message-ID for traceability.
        val antiThreadId = UUID.randomUUID()
        return mapOf(
            "List-Unsubscribe" to mailto,
            "List-Unsubscribe-Post" to "List-Unsubscribe=One-Click",
            "Auto-Submitted" to "auto-generated",
            "X-Auto-Response-Suppress" to "All",
            "Precedence" to "bulk",
            "Message-ID" to "<retry-$deliveryId-$antiThreadId@qleex.com>",
            // Keep the anti-threading hint on retries too (own unique id) so a
            // retried email never collapses under the original in Gmail.
            "X-Entity-Ref-ID" to antiThreadId.toString(),
            "X-Qleex-Template" to template,
            "X-Qleex-Locale" to "ru",
        )
    }
}
