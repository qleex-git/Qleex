package com.qleex.notifications.transport.postbox

import com.fasterxml.jackson.databind.JsonNode
import com.qleex.notifications.engagement.EmailEngagementService
import com.qleex.notifications.engagement.EngagementAction
import com.qleex.notifications.enums.DeliveryStatus
import com.qleex.notifications.enums.FailureClass
import com.qleex.notifications.repository.NotificationDeliveryRepository
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Component
import org.springframework.transaction.annotation.Propagation
import org.springframework.transaction.annotation.Transactional
import java.time.Instant

/**
 * Dispatches a verified, non-duplicate Postbox webhook event to the right handler. Runs in a
 * single transaction with the dedup-row insert so a duplicate event aborts both the insert
 * and the state mutation.
 *
 *  - Bounce         → `NotificationDelivery.status = FAILED`, `failureClass = PERMANENT`.
 *  - Complaint      → same; the visible side-effect for the user is the suppression list
 *                     entry that Postbox writes itself.
 *  - Delivery       → `status = SENT` (already SENT after the API call; this is the upgrade to
 *                     "delivered to recipient mail server"). Wired distinctly so we can tighten
 *                     to a separate column later if product wants the distinction surfaced.
 *  - Open / Click   → forwarded to `EmailEngagementService`, which re-checks the user's
 *                     ANALYTICS consent at webhook time and only writes a row when consent is
 *                     still on (defence in depth — config-set already gates emission).
 *  - Subscription   → mirror to `NotificationCategoryOptOut` via the unsubscribe service. The
 *                     full unsubscribe stack (controller + token service) lands in Task #8
 *                     of the plan; this dispatcher gracefully no-ops via the optional bean
 *                     until it does.
 *
 * Unknown event types are recorded in the dedup table but otherwise ignored — keeps the
 * webhook pipeline safe through Postbox feature additions without an immediate code change.
 */
@Component
class PostboxWebhookEventDispatcher(
    private val deliveryRepository: NotificationDeliveryRepository,
    private val dedupRepository: NotificationEmailWebhookDedupRepository,
    private val engagementService: EmailEngagementService,
    private val suppressionService: com.qleex.notifications.EmailSuppressionService,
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
            "delivery" -> markDelivered(providerMessageId)
            "open" -> recordEngagement(providerMessageId, EngagementAction.OPEN, occurredAt, body, "open")
            "click" -> recordEngagement(providerMessageId, EngagementAction.CLICK, occurredAt, body, "click")
            "subscription", "subscriptionchange" -> {
                // Wired into UnsubscribeService in Task #8.
                log.debug("Postbox webhook: subscription change for messageId={} (unsubscribe service stubbed)", providerMessageId)
            }
            else -> {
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

    private fun markDelivered(providerMessageId: String) {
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
            // which we capture by stamping `sentAt` precisely. A future migration adds a
            // dedicated DELIVERED enum value if ops need to surface it on the operator UI.
            delivery.sentAt = Instant.now()
            deliveryRepository.save(delivery)
        }
    }
}
