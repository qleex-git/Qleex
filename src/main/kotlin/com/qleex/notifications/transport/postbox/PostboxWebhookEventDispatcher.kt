package com.qleex.notifications.transport.postbox

import com.qleex.notifications.contact.PiiMasker
import com.qleex.notifications.email.EmailCanaryProperties
import com.qleex.notifications.engagement.EmailEngagementService
import com.qleex.notifications.engagement.EngagementAction
import com.qleex.notifications.entity.NotificationDelivery
import com.qleex.notifications.enums.DeliveryStatus
import com.qleex.notifications.enums.FailureClass
import com.qleex.notifications.repository.NotificationDeliveryRepository
import com.qleex.notifications.synthetic.EmailSyntheticProperties
import com.qleex.notifications.unsubscribe.UnsubscribeService
import com.qleex.retention.enums.SuppressionCategory
import io.micrometer.core.instrument.MeterRegistry
import io.micrometer.core.instrument.Timer
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Component
import org.springframework.transaction.annotation.Propagation
import org.springframework.transaction.annotation.Transactional
import tools.jackson.databind.JsonNode
import java.time.Duration
import java.time.Instant
import java.util.concurrent.TimeUnit

/**
 * Dispatches a verified, non-duplicate Postbox webhook event to the right handler. Runs in a
 * single transaction with the dedup-row insert so a duplicate event aborts both the insert
 * and the state mutation.
 *
 * Event-type coverage matches the eight types Yandex Postbox emits per
 * [yandex.cloud/en/docs/postbox/concepts/notification][1]:
 *
 *  - Bounce         → `NotificationDelivery.status = FAILED`, `failureClass = PERMANENT`.
 *                     Postbox emits only `bounceType=Permanent`; transient failures arrive as
 *                     DeliveryDelay instead.
 *  - Complaint      → same; the visible side-effect is the row in our local
 *                     `email_suppression` table (Postbox has no suppression API of its own).
 *  - Delivery       → `status = SENT` (already SENT after the SDK call; this is the upgrade
 *                     to "delivered to recipient mail server"). Wired distinctly so we can
 *                     tighten to a separate column later if product wants the distinction.
 *  - Open / Click   → forwarded to `EmailEngagementService`, which re-checks the user's
 *                     ANALYTICS consent at webhook time and only writes a row when consent
 *                     is still on (defence in depth — config-set already gates emission).
 *  - Unsubscribe    → resolve the user via providerMessageId → NotificationDelivery, map the
 *                     original `eventType` to a marketing-stream `SuppressionCategory`, and
 *                     call `UnsubscribeService.applyOptOut`. Defense-in-depth alongside the
 *                     URL-token path in `UnsubscribeController` — both routes converge on the
 *                     same idempotent service call. Transactional categories (BOOKING_*) are
 *                     intentionally NOT mapped; per RFC 8058 + product design they continue
 *                     to deliver regardless of opt-out.
 *  - DeliveryDelay  → metric counter only (`notification.email.webhook.delivery_delay`). No
 *                     row mutation — the delivery is in-flight and may still resolve. The
 *                     existing retry processor backstops actual failures.
 *  - Send           → silent skip. Postbox emits Send when it has accepted the message for
 *                     processing — we already capture this via the SDK call's return value.
 *                     Re-recording here would be redundant.
 *
 * Unknown event types are recorded in the dedup table but otherwise ignored — keeps the
 * webhook pipeline safe through Postbox feature additions without an immediate code change.
 *
 * [1]: https://yandex.cloud/en/docs/postbox/concepts/notification
 */
@Component
class PostboxWebhookEventDispatcher(
    private val deliveryRepository: NotificationDeliveryRepository,
    private val dedupRepository: NotificationEmailWebhookDedupRepository,
    private val engagementService: EmailEngagementService,
    private val suppressionService: com.qleex.notifications.EmailSuppressionService,
    private val unsubscribeService: UnsubscribeService,
    private val meterRegistry: MeterRegistry,
    // PR-20 — synthetic canary lag tracking. PR-20 review-fix MED-1:
    // EmailCanaryProperties is registered via @ConfigurationPropertiesScan
    // and is therefore ALWAYS injectable in production regardless of the
    // app.email.canary.enabled flag (which gates only the scheduler bean,
    // not the properties class). The runtime "disabled" gate is the
    // recipient.isBlank() check in recordCanaryLagIfApplicable. The
    // nullable type + default null is solely for unit-test convenience
    // (constructor calls without a Spring container).
    private val canaryProperties: EmailCanaryProperties? = null,
    // PR-§11.5 B3c — campaign auto-pause hook. Nullable default for the
    // unit-test convenience reasons noted above; production wiring is
    // unconditional via @Component on EmailCampaignAutoPauseService.
    private val campaignAutoPauseService: com.qleex.notifications.campaigns.EmailCampaignAutoPauseService? = null,
    // ADR 0012 §Phase 6.3 — daily synthetic-template probe bucketing.
    // EmailSyntheticProperties is registered via @ConfigurationPropertiesScan
    // (always injectable in prod regardless of `app.email.synthetic.enabled`,
    // which only gates the scheduler bean). The runtime gate is the
    // recipient-blank check inside recordSyntheticIfApplicable. Nullable
    // default for unit-test convenience.
    private val syntheticProperties: EmailSyntheticProperties? = null,
) {
    private val log = LoggerFactory.getLogger(PostboxWebhookEventDispatcher::class.java)

    // REQUIRES_NEW so the dedup-row insert + downstream state mutation always commit
    // atomically, regardless of any caller-level transaction wrapper. Without REQUIRES_NEW,
    // a future caller wrapping `dispatch()` in its own @Transactional would let the
    // DataIntegrityViolationException at the dedup PK violation rollback the outer TX
    // instead of bubbling cleanly to PostboxWebhookController.handle for the 204 path.
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    fun dispatch(
        eventKey: String,
        providerMessageId: String,
        eventType: String,
        occurredAt: Instant,
        cleanupAfter: Instant,
        body: JsonNode,
    ) {
        // Dedup insert FIRST so a unique-constraint violation aborts the whole transaction —
        // including any state mutation below — and the controller's catch turns it into 204.
        dedupRepository.save(
            NotificationEmailWebhookDedup(
                eventKey = eventKey,
                providerMessageId = providerMessageId,
                eventType = eventType,
                occurredAt = occurredAt,
                cleanupAfter = cleanupAfter,
            ),
        )

        when (eventType.lowercase()) {
            "bounce" -> applyBounceLike(providerMessageId, FailureClass.PERMANENT, body, "Bounce")
            "complaint" -> applyBounceLike(providerMessageId, FailureClass.PERMANENT, body, "Complaint")
            "delivery" -> markDelivered(providerMessageId, occurredAt)
            "open" -> recordEngagement(providerMessageId, EngagementAction.OPEN, occurredAt, body, "open")
            "click" -> recordEngagement(providerMessageId, EngagementAction.CLICK, occurredAt, body, "click")
            "unsubscribe" -> applyUnsubscribe(providerMessageId, body)
            "deliverydelay" -> recordDeliveryDelay(providerMessageId, body)
            "send" -> {
                // Postbox emits Send when it has accepted the message into its outbound queue.
                // We already record this state from the SDK call's return value in
                // YandexPostboxEmailProvider.send. No additional state mutation needed.
                log.debug("Postbox webhook Send: messageId={} acknowledged (no-op)", providerMessageId)
            }
            else -> {
                meterRegistry.counter(
                    "notification.email.webhook.unknown_event",
                    "eventType",
                    eventType.lowercase(),
                ).increment()
                log.info("Postbox webhook: unknown eventType '{}' for messageId={} — recorded in dedup, no action", eventType, providerMessageId)
            }
        }
    }

    private fun applyBounceLike(providerMessageId: String, failure: FailureClass, body: JsonNode, kind: String) {
        val delivery = deliveryRepository.findFirstByProviderMessageId(providerMessageId)
        if (delivery == null) {
            // Unknown messageId — Postbox event arrived but we have no row to update. Could
            // happen if the row was deleted (retention) or the messageId is from an out-of-band
            // send. Log and move on; the dedup row stays so we don't reprocess. Note: we still
            // record the suppression below — the address is bad regardless of whether we have
            // a delivery row in our DB.
            log.warn("Postbox webhook {}: NotificationDelivery row not found for messageId={}", kind, providerMessageId)
        } else {
            delivery.status = DeliveryStatus.FAILED
            delivery.failureClass = failure
            delivery.failedAt = Instant.now()
            delivery.errorMessage = extractFailureReason(body, kind)
            deliveryRepository.save(delivery)
            log.info("Postbox webhook {} applied: deliveryId={}, providerMessageId={}", kind, delivery.id, providerMessageId)
            // ADR 0012 §Phase 6.3 — bucket synthetic-probe bounces/complaints
            // to their own counter so per-template delivery-failure signal
            // doesn't drown in real-user noise. Same recipient-match pattern
            // as the canary lag tracking below.
            recordSyntheticIfApplicable(delivery, kind)
        }

        // Audit-2026-05-09 Phase 7 part 2: account-level suppression. Postbox does not maintain
        // its own list — protecting sender reputation requires us to refuse subsequent sends
        // ourselves. We extract the recipient (and bounce subtype, when present) from the body
        // rather than trusting the delivery row, because (a) the row may be missing per the
        // branch above, and (b) one bounce event can carry multiple recipients in
        // bouncedRecipients[]. Recording all of them is correct.
        when (kind) {
            "Bounce" -> recordBounceSuppressions(body, providerMessageId)
            "Complaint" -> recordComplaintSuppressions(body, providerMessageId)
        }

        // PR-§11.5 B3c — campaign auto-pause hook. Only fires when the
        // delivery row exists AND carries a campaign_id (campaign sends).
        // Runs in its own REQUIRES_NEW TX so a counter-increment failure
        // never rolls back the suppression record above.
        if (delivery != null && delivery.campaignId != null && campaignAutoPauseService != null) {
            try {
                when (kind) {
                    "Bounce" -> campaignAutoPauseService.onBounce(delivery)
                    "Complaint" -> campaignAutoPauseService.onComplaint(delivery)
                }
            } catch (e: Exception) {
                // Auto-pause is best-effort — the suppression record is
                // the load-bearing correctness primitive. Log and move on.
                log.error(
                    "Postbox webhook {} auto-pause failure for campaign={}: {}",
                    kind, delivery.campaignId, e.message, e,
                )
            }
        }
    }

    private fun recordBounceSuppressions(body: JsonNode, providerMessageId: String) {
        // Only Permanent bounces poison the address. Transient (mailbox full, greylisting)
        // resolve themselves and re-suppressing on transient would over-block legitimate users.
        val bounceType = body.path("bounce").path("bounceType").asText("")
        if (bounceType != "Permanent") {
            return
        }
        val bounceSubtype = body.path("bounce").path("bounceSubType").asText("").ifBlank { null }
        body.path("bounce").path("bouncedRecipients").forEach { recipientNode ->
            val email = recipientNode.path("emailAddress").asText("")
            if (email.isNotBlank() && !isSyntheticRecipient(email)) {
                suppressionService.recordHardBounce(email, bounceSubtype, providerMessageId)
            }
        }
    }

    private fun recordComplaintSuppressions(body: JsonNode, providerMessageId: String) {
        body.path("complaint").path("complainedRecipients").forEach { recipientNode ->
            val email = recipientNode.path("emailAddress").asText("")
            if (email.isNotBlank() && !isSyntheticRecipient(email)) {
                suppressionService.recordComplaint(email, providerMessageId)
            }
        }
    }

    /**
     * ADR 0012 §Phase 6.3 review-fix CRITICAL-1 — guard the suppression-list
     * registration against the synthetic-template-monitor recipient.
     *
     * Without this guard, a single bounce of the monitor's mailbox triggers
     * [EmailSuppressionService.recordHardBounce], which adds the address to
     * the suppression table. The pre-send gate in
     * [com.qleex.notifications.delivery.EmailDeliveryService.send] then
     * refuses every subsequent probe with a synchronous Failed result.
     * The synthetic monitor's `email.synthetic.sent` counter stops
     * incrementing, the daily run completes "successfully" with zero
     * sends, and the `EmailSyntheticDidNotRun` alert fires for the wrong
     * reason — silently masking the actual bounce signal it was designed
     * to detect.
     *
     * The recipient match is the same identifier the bucketing logic in
     * [recordSyntheticIfApplicable] uses; case-insensitive to be tolerant
     * of MTA canonicalisation. Returns `false` when `syntheticProperties`
     * is null or its recipient is blank — same defence-in-depth as the
     * matched bucketing code.
     */
    private fun isSyntheticRecipient(email: String): Boolean {
        val syntheticRecipient = syntheticProperties?.recipient?.takeIf { it.isNotBlank() } ?: return false
        return email.equals(syntheticRecipient, ignoreCase = true)
    }

    /**
     * SES v2 webhook envelopes nest event-specific fields under their type-named key, e.g.
     * `{ "eventType": "Bounce", "bounce": { "bounceType": "Permanent", "bouncedRecipients": [...] } }`.
     * We dig in this order:
     *  1. Standard SES paths: `bounce.bouncedRecipients[0].diagnosticCode`, then `bounce.bounceType`.
     *  2. Top-level `reason` (some Postbox builds flatten the envelope).
     *  3. Fall back to the literal event-type label so we never persist an empty error.
     */
    private fun extractFailureReason(body: JsonNode, kind: String): String {
        val nestedKey = kind.lowercase()
        body.path(nestedKey).path("bouncedRecipients").firstOrNull()?.path("diagnosticCode")?.asText("")
            ?.takeIf { it.isNotBlank() }?.let { return it.take(512) }
        // Mask the complainant address — audit-A1: this string lands in
        // `notification_deliveries.error_message`, surfaced through the
        // admin archive DTO. 152-ФЗ minimisation: a user who flagged our
        // email as spam should not have their full address persisted in
        // an operator-visible column. The masked form (`a***@example.com`)
        // preserves debug value.
        body.path(nestedKey).path("complainedRecipients").firstOrNull()?.path("emailAddress")?.asText("")
            ?.takeIf { it.isNotBlank() }?.let { return "complaint from ${PiiMasker.maskEmail(it)}" }
        body.path(nestedKey).path("bounceType").asText("").takeIf { it.isNotBlank() }?.let { return it }
        body.path("reason").asText("").takeIf { it.isNotBlank() }?.let { return it.take(512) }
        return kind
    }

    private fun recordEngagement(
        providerMessageId: String,
        action: EngagementAction,
        occurredAt: Instant,
        body: JsonNode,
        nestedKey: String,
    ) {
        // SES v2 nests open/click metadata under a key matching the event type (lowercase).
        // Defensive: if Postbox flattens the payload (some builds do), fall back to top-level fields.
        val ua = body.path(nestedKey).path("userAgent").asText("")
            .ifBlank { body.path("userAgent").asText("") }
            .ifBlank { null }
        // Country derivation from the IP address requires SypexGeoService, which lives outside
        // the notification slice. Persist null here; ops can backfill from `ipAddress` later
        // if regulatory requests demand it. The IP itself is NEVER stored — invariant from
        // legal-full-plan.md retention-rules section.
        engagementService.recordIfConsented(
            providerMessageId = providerMessageId,
            action = action,
            occurredAt = occurredAt,
            userAgentShort = ua,
            countryCode = null,
        )
    }

    private fun markDelivered(providerMessageId: String, occurredAt: Instant) {
        val delivery = deliveryRepository.findFirstByProviderMessageId(providerMessageId)
        if (delivery == null) {
            log.debug("Postbox webhook Delivery: no NotificationDelivery row for messageId={}", providerMessageId)
            return
        }
        // Only flip if the row is still in a non-terminal state. A late Delivery event after a
        // Bounce should not undo the bounce.
        if (delivery.status == DeliveryStatus.SENT) {
            // Status enum doesn't currently have a DELIVERED value — the SENT state already
            // implies "Postbox accepted"; the Delivery webhook provides "recipient MX accepted"
            // which we capture by stamping `sentAt` to the event's `occurredAt` (the actual
            // MX-acceptance time, not the wall-clock at webhook receipt — webhook latency can
            // be minutes, especially for bridged Cloud Function deliveries). A future migration
            // adds a dedicated DELIVERED enum value if ops need to surface it on the operator UI.
            delivery.sentAt = occurredAt
            deliveryRepository.save(delivery)
            // PR-20 plan §10.6 — synthetic email canary delivery-event lag.
            // The send-side signal (EmailCanaryScheduler.send →
            // email.canary.send counter) catches Postbox-API-side breakage
            // immediately. This is the END-TO-END signal: from canary send
            // to recipient-MX-accept Delivery webhook event. A regression in
            // DKIM, DNS, recipient-side throttling, or webhook bridge
            // breakage shows up as missing or stale `email.canary.lag`
            // samples — alert if no sample within 5 min.
            //
            // PR-20 review-fix MED-2: gated on the SENT branch so a late
            // Delivery event for a row already in FAILED / PENDING state
            // does NOT inflate the canary distribution with a value that
            // doesn't represent a healthy delivery path. Canary lag
            // semantics: "time from send to confirmed SENT→DELIVERED
            // transition", not "any Delivery event regardless of row state".
            recordCanaryLagIfApplicable(delivery, occurredAt)
            // ADR 0012 §Phase 6.3 — bucket synthetic-probe deliveries to a
            // per-template counter. Pairs with email.synthetic.sent (send-side)
            // and email.synthetic.{bounce,complaint} (failure-side) to give a
            // template-resolved health signal in Grafana. Recipient-match
            // pattern + SENT-state gate identical to the canary lag tracking
            // above.
            recordSyntheticIfApplicable(delivery, "Delivery")
        }
    }

    /**
     * PR-20 §10.6 — record the canary delivery-event lag when this Delivery
     * event is for the configured canary recipient. Recipient match is the
     * identifier — the canary scheduler always sends to a single dedicated
     * mailbox (`app.email.canary.recipient`, e.g. `canary@qleex.com`), so a
     * Delivery event whose row's `recipient` field equals that address can
     * only be from a canary fire.
     *
     * No-op when `canaryProperties.recipient` is blank (the primary runtime
     * gate — operator hasn't configured the canary mailbox). Also no-op when
     * `canaryProperties` itself is null, but that path is reachable only in
     * unit tests; in production the bean is always wired via
     * `@ConfigurationPropertiesScan` regardless of the
     * `app.email.canary.enabled` flag.
     *
     * Operational requirement: the canary recipient MUST be a mailbox the
     * engineering team controls AND that no real Qleex user can register
     * with (PR-20 review-fix LOW-2). The standard pattern — an address
     * under `qleex.com` like `canary@qleex.com` — satisfies both:
     * engineering controls the MX, and a user signing up cannot receive
     * mail at the address even if they register the same string. A
     * collision under a third-party domain (e.g. `canary@gmail.com`)
     * WOULD pollute the lag distribution with that user's actual booking-
     * confirmed deliveries.
     *
     * Records both:
     *   - `email.canary.lag` (Timer with percentile-histogram buckets) —
     *     distribution of send→delivered lag. Drives
     *     `histogram_quantile(0.95, sum by (le) (rate(email_canary_lag_seconds_bucket[10m]))) > 60`
     *     alerts. PR-20 review-fix HIGH-1 — `publishPercentileHistogram()`
     *     emits `_bucket` series that `histogram_quantile()` consumes;
     *     the earlier `publishPercentiles()` form emitted `{quantile=...}`
     *     gauges instead, which `histogram_quantile()` cannot read (the
     *     alert would have always evaluated to NaN).
     *   - `email.canary.delivered` (Counter) — heartbeat for "no delivery
     *     event in 10 min" detection (alert on `rate() == 0`)
     */
    private fun recordCanaryLagIfApplicable(
        delivery: NotificationDelivery,
        occurredAt: Instant,
    ) {
        val canaryRecipient = canaryProperties?.recipient?.takeIf { it.isNotBlank() } ?: return
        if (delivery.recipient != canaryRecipient) return
        // delivery.createdAt is the send-side wall-clock (row insert time,
        // ~ms after the SDK call returns). occurredAt is the MX-accept
        // wall-clock from the Postbox event payload. Their delta is the
        // end-to-end lag — typically 1-30s for healthy paths, 60s+ when
        // recipient-side queueing or bridge backpressure kicks in.
        val lag = Duration.between(delivery.createdAt, occurredAt)
        // Cap at 0 to defend against clock skew between the API server and
        // the Postbox event source (the row's createdAt should always be
        // before the MX-accept event, but a 1-2s clock drift would
        // produce a negative duration that pollutes the distribution).
        val lagPositive = if (lag.isNegative) Duration.ZERO else lag
        Timer.builder("email.canary.lag")
            .description("Lag from canary send to recipient-MX-accept Delivery webhook event")
            // PR-20 review-fix HIGH-1: histogram buckets (NOT
            // publishPercentiles gauges) so Prometheus `histogram_quantile`
            // can compute aggregatable percentiles across replicas. SLO
            // bucket boundaries chosen for the canary's expected range:
            // 5s = healthy, 30s = warn, 60s = breach, 120s = page.
            .publishPercentileHistogram()
            .serviceLevelObjectives(
                Duration.ofSeconds(5),
                Duration.ofSeconds(30),
                Duration.ofSeconds(60),
                Duration.ofSeconds(120),
            )
            .register(meterRegistry)
            .record(lagPositive.toMillis(), TimeUnit.MILLISECONDS)
        meterRegistry.counter("email.canary.delivered").increment()
        // PR-20 review-fix MED-3: log lag in ms (not truncated seconds).
        // Sub-second lags previously logged as `0s`, hiding healthy
        // performance signals from the operator log during incident
        // triage.
        log.info(
            "email-canary: delivery-event lag={}ms (recipient={}, providerMessageId={}, deliveryId={})",
            lagPositive.toMillis(),
            com.qleex.notifications.contact.PiiMasker.maskEmail(canaryRecipient),
            delivery.providerMessageId,
            delivery.id,
        )
    }

    /**
     * ADR 0012 §Phase 6.3 — bucket Bounce / Complaint / Delivery events for
     * synthetic-template probes (sent by [com.qleex.notifications.synthetic.EmailSyntheticTemplateMonitor]).
     *
     * Identification: recipient match against `app.email.synthetic.recipient`.
     * The synthetic monitor sends every probe to one engineering-controlled
     * mailbox (operational invariant — boot validator
     * [com.qleex.notifications.synthetic.EmailSyntheticStartupValidator]
     * enforces it's distinct from canary AND not on a public-mail domain),
     * so a webhook whose row.recipient matches that address is necessarily a
     * synthetic probe.
     *
     * Counters emitted (cardinality bounded: 34 templates × 3 event kinds
     * ≈ 100 series — webhook side carries ONLY `template`, not `locale`,
     * because [com.qleex.notifications.entity.NotificationDelivery] has no
     * locale column. Send-side counters in [EmailSyntheticTemplateMonitor]
     * carry both `template` and `locale` tags; the webhook asymmetry is
     * a known limitation, not a bug):
     *   - `email.synthetic.bounce{template}` — permanent delivery
     *     failure on a synthetic recipient. Grafana alert: > 0 in 24h →
     *     page (the address is engineering-owned; a bounce means the
     *     mailbox is broken or the DNS / DKIM path regressed).
     *   - `email.synthetic.complaint{template}` — recipient marked
     *     the synthetic-probe message as spam. Should be zero (the recipient
     *     is engineering's own inbox). Anything > 0 = misconfiguration.
     *   - `email.synthetic.delivered{template}` — heartbeat. Driven
     *     by the Delivery webhook event. Grafana alert: rate() == 0 for a
     *     given template > 25h = the daily probe didn't reach inbox; ops
     *     investigates.
     *
     * Template extraction at webhook time inverts the send-side prefix
     * convention: `SYNTHETIC_PROBE_BOOKING_CONFIRMED` → `booking-confirmed`.
     * Round-trippability is CI-asserted by
     * `EmailSyntheticTemplateMonitorTest.every template name round-trips
     * through the SYNTHETIC_PROBE_ transform`. Falls back to "unknown" if
     * the eventType column is blank, so an unexpected delivery row shape
     * doesn't NPE the entire dispatcher.
     */
    private fun recordSyntheticIfApplicable(
        delivery: com.qleex.notifications.entity.NotificationDelivery,
        kind: String,
    ) {
        val syntheticRecipient = syntheticProperties?.recipient?.takeIf { it.isNotBlank() } ?: return
        if (!delivery.recipient.equals(syntheticRecipient, ignoreCase = true)) return

        // Template name reconstruction from eventType: the send side stores
        // it as `SYNTHETIC_PROBE_BOOKING_CONFIRMED`; the inverse transform
        // (strip prefix, lowercase, _ → -) yields `booking-confirmed` back.
        // Round-trippability is CI-pinned (EmailSyntheticTemplateMonitorTest
        // — "every template name round-trips ..."). `ifBlank { "unknown" }`
        // is the fallback for the legacy / corrupted row shape; round-trip
        // failure for a new template that breaks the [a-z0-9-] contract
        // would be caught at PR time by the CI gate, not silently here.
        val template = delivery.eventType
            .removePrefix("SYNTHETIC_PROBE_")
            .lowercase()
            .replace('_', '-')
            .ifBlank { "unknown" }
        // Locale isn't stored on NotificationDelivery (no column today). For
        // synthetic-bucket telemetry, the (template, kind) pair is what
        // matters; locale would be a future refinement when the entity gets
        // a locale column. Send-side counters (email.synthetic.sent +
        // render.fail + send.fail in EmailSyntheticTemplateMonitor) DO carry
        // locale, so per-locale render+send health IS observable just not
        // per-locale delivery/bounce/complaint health.
        val metricName = when (kind) {
            "Bounce" -> "email.synthetic.bounce"
            "Complaint" -> "email.synthetic.complaint"
            "Delivery" -> "email.synthetic.delivered"
            else -> {
                // Defensive — unexpected kind passed by future webhook handler
                // adding a new event type. Log and skip (don't fabricate a
                // metric series for an unknown bucket).
                log.warn("recordSyntheticIfApplicable: unexpected kind={} for deliveryId={}", kind, delivery.id)
                return
            }
        }
        meterRegistry.counter(metricName, "template", template).increment()
        log.info(
            "Postbox webhook {} bucketed to synthetic: template={} deliveryId={} recipient={}",
            kind, template, delivery.id,
            com.qleex.notifications.contact.PiiMasker.maskEmail(syntheticRecipient),
        )
    }

    /**
     * Postbox `Unsubscribe` event — user used the List-Unsubscribe mechanism (RFC 8058) on
     * a marketing-stream email. Resolves the user via `providerMessageId → NotificationDelivery`,
     * maps the original outbox `eventType` to a `SuppressionCategory`, and applies the opt-out
     * idempotently.
     *
     * Why not just trust the URL-token path in `UnsubscribeController` (which already handles
     * the same click)? Defense-in-depth — if our backend is briefly unreachable when the
     * mailbox provider POSTs the URL, Postbox still emits the webhook event from its own
     * tracking infrastructure and we recover the signal here.
     *
     * Mapping table — only marketing-stream `DomainEventType` values translate. Transactional
     * categories (BOOKING_*, REVIEW_*, REMINDER_*) intentionally have no entry: per RFC 8058 +
     * product design they continue to deliver regardless of opt-out.
     *
     * Mismapped or unknown source category → log + counter, no opt-out applied (the URL-token
     * path with its proper category encoding remains the authoritative source).
     */
    private fun applyUnsubscribe(providerMessageId: String, body: JsonNode) {
        val delivery = deliveryRepository.findFirstByProviderMessageId(providerMessageId)
        if (delivery == null) {
            log.warn("Postbox webhook Unsubscribe: no NotificationDelivery row for messageId={} — cannot resolve user", providerMessageId)
            meterRegistry.counter("notification.email.webhook.unsubscribe", "outcome", "no_delivery_row").increment()
            return
        }

        val category = mapEventTypeToSuppressionCategory(delivery.eventType)
        if (category == null) {
            // No mapping for this eventType: either transactional (BOOKING_*,
            // REMINDER_*, REVIEW_*) which intentionally honour-no-opt-out
            // per RFC 8058 + product policy, OR a future event type added
            // without its corresponding MARKETING_SUPPRESSION_MAPPING entry
            // (operator action required — the opt-out was silently lost).
            // Log + counter so ops can spot the latter.
            log.info(
                "Postbox webhook Unsubscribe: deliveryId={}, eventType='{}' for messageId={} not mappable to SuppressionCategory — no opt-out applied",
                delivery.id, delivery.eventType, providerMessageId,
            )
            meterRegistry.counter(
                "notification.email.webhook.unsubscribe",
                "outcome", "unmapped_category",
                "eventType", delivery.eventType,
            ).increment()
            return
        }

        // `body.subscription.contactList` (when populated by Postbox) is informational here —
        // the authoritative category mapping comes from our own delivery row.
        // `requireNotNull` over `!!` per project Kotlin coding-style: a persisted
        // NotificationDelivery always has a non-null `user.id` (JPA-generated post-persist),
        // but a partially-constructed entity reaching this path (test fixture, future
        // refactor) would benefit from the named diagnostic over an opaque NPE.
        val userId = requireNotNull(delivery.user.id) {
            "NotificationDelivery.user.id must be non-null for persisted entity (providerMessageId=$providerMessageId)"
        }
        val applied = unsubscribeService.applyOptOut(
            userId = userId,
            category = category,
            source = "postbox-webhook",
        )
        meterRegistry.counter(
            "notification.email.webhook.unsubscribe",
            "outcome", if (applied) "applied" else "already_applied",
            "category", category.name,
        ).increment()
    }

    private fun recordDeliveryDelay(providerMessageId: String, body: JsonNode) {
        // Postbox emits DeliveryDelay for transient failures (greylisting, mailbox-full,
        // recipient MX timeout). The retry processor backstops actual final-state failures —
        // here we just surface the signal to ops dashboards. No row mutation: the delivery
        // is in-flight and may yet land or bounce. Acting on it would race with the eventual
        // terminal Delivery / Bounce event.
        val reason = body.path("deliveryDelay").path("delayType").asText("")
            .ifBlank { body.path("delayType").asText("") }
            .ifBlank { "unspecified" }
        meterRegistry.counter(
            "notification.email.webhook.delivery_delay",
            "delayType", reason,
        ).increment()
        log.info("Postbox webhook DeliveryDelay: messageId={}, delayType={}", providerMessageId, reason)
    }

    private fun mapEventTypeToSuppressionCategory(eventType: String): SuppressionCategory? =
        MARKETING_SUPPRESSION_MAPPING[eventType]

    companion object {
        /**
         * Mapping from marketing-stream `DomainEventType.name` to the
         * `SuppressionCategory` that an unsubscribe click applies to.
         * Source of truth for both:
         *  - The webhook Unsubscribe-event handler (Postbox click on
         *    List-Unsubscribe URL).
         *  - PR-38 `MarketingConsentGate.MARKETING_EVENT_TYPES`.
         *
         * Transactional event types (BOOKING_*, REVIEW_*, REMINDER_*)
         * are intentionally absent — per RFC 8058 + product policy
         * they continue to deliver regardless of opt-out.
         *
         * Visible to tests so a CI guard can pin the 1:1 invariant
         * between marketing event types and their suppression target.
         */
        internal val MARKETING_SUPPRESSION_MAPPING: Map<String, SuppressionCategory> = mapOf(
            "REBOOK_REMINDER" to SuppressionCategory.REBOOK_REMINDERS,
            "DAILY_SUMMARY" to SuppressionCategory.DAILY_SUMMARY,
            "BIRTHDAY_GREETING" to SuppressionCategory.BIRTHDAY_MESSAGES,
            "AFTERCARE_SENT" to SuppressionCategory.AFTERCARE_TIPS,
            "ABANDONED_BOOKING_RECOVERY" to SuppressionCategory.ABANDONED_BOOKING,
            // PR-§11.5 — admin-driven marketing campaigns. The worker
            // sets eventType = EmailCampaignBatchProcessor.CAMPAIGN_EVENT_TYPE
            // ("EMAIL_CAMPAIGN_SEND"). Without this entry the RFC 8058
            // one-click List-Unsubscribe webhook path silently drops
            // opt-outs from campaign emails — 38-ФЗ compliance gap (the
            // URL-token path still works but mailbox clients increasingly
            // prefer the webhook).
            "EMAIL_CAMPAIGN_SEND" to SuppressionCategory.PROMO_CAMPAIGNS,
        )
    }
}
