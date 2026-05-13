package com.qleex.notifications.transport.postbox

import com.qleex.notifications.engagement.EmailEngagementService
import com.qleex.notifications.engagement.EngagementAction
import com.qleex.notifications.enums.DeliveryStatus
import com.qleex.notifications.enums.FailureClass
import com.qleex.notifications.repository.NotificationDeliveryRepository
import com.qleex.notifications.unsubscribe.UnsubscribeService
import com.qleex.retention.enums.SuppressionCategory
import io.micrometer.core.instrument.MeterRegistry
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Component
import org.springframework.transaction.annotation.Propagation
import org.springframework.transaction.annotation.Transactional
import tools.jackson.databind.JsonNode
import java.time.Instant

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
            if (email.isNotBlank()) {
                suppressionService.recordHardBounce(email, bounceSubtype, providerMessageId)
            }
        }
    }

    private fun recordComplaintSuppressions(body: JsonNode, providerMessageId: String) {
        body.path("complaint").path("complainedRecipients").forEach { recipientNode ->
            val email = recipientNode.path("emailAddress").asText("")
            if (email.isNotBlank()) {
                suppressionService.recordComplaint(email, providerMessageId)
            }
        }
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
        body.path(nestedKey).path("complainedRecipients").firstOrNull()?.path("emailAddress")?.asText("")
            ?.takeIf { it.isNotBlank() }?.let { return "complaint from $it" }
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
        }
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
            // Postbox emitted Unsubscribe for a transactional email. URL-token path will reject
            // any token tied to a non-suppressible category too. Log + counter for ops dashboard.
            log.info(
                "Postbox webhook Unsubscribe: eventType='{}' for messageId={} not mappable to SuppressionCategory — transactional, no opt-out applied",
                delivery.eventType, providerMessageId,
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

    private fun mapEventTypeToSuppressionCategory(eventType: String): SuppressionCategory? = when (eventType) {
        "REBOOK_REMINDER" -> SuppressionCategory.REBOOK_REMINDERS
        "DAILY_SUMMARY" -> SuppressionCategory.DAILY_SUMMARY
        "BIRTHDAY_GREETING" -> SuppressionCategory.BIRTHDAY_MESSAGES
        "AFTERCARE_SENT" -> SuppressionCategory.AFTERCARE_TIPS
        "ABANDONED_BOOKING_RECOVERY" -> SuppressionCategory.ABANDONED_BOOKING
        else -> null
    }
}
