package com.qleex.notifications.admin

import com.qleex.audit.AuditService
import com.qleex.common.exception.BusinessRuleException
import com.qleex.common.response.ApiResponse
import com.qleex.users.entity.User
import jakarta.validation.Valid
import jakarta.validation.constraints.NotBlank
import org.slf4j.LoggerFactory
import org.springframework.http.ResponseEntity
import org.springframework.security.access.prepost.PreAuthorize
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController
import tools.jackson.databind.JsonNode
import tools.jackson.databind.ObjectMapper
import java.time.Clock
import java.time.Duration
import java.time.Instant

/**
 * Plan §13.6 — admin tool to simulate Postbox webhook events for an existing
 * `notification_delivery` row, bypassing the HMAC-verified bridge.
 *
 * Why this exists: ops needs to test the end-to-end suppression flow + the
 * dispatcher's downstream handlers (mark-delivered, apply-bounce, apply-
 * complaint, apply-unsubscribe, record-engagement) without sending real
 * mail and waiting for a real bounce. Particularly useful for:
 *
 *  - Verifying a deployed handler change against a known delivery row.
 *  - Reproducing a customer-reported issue ("my email never arrived")
 *    without re-sending and waiting hours.
 *  - Smoke-testing the dispatcher path after a deploy that touched
 *    PostboxWebhookEventDispatcher / EmailSuppressionService.
 *
 * Security model: this endpoint MUTATES real DB state — a simulated
 * Bounce flips the delivery row to FAILED, adds the recipient to the
 * suppression list, etc. The simulation is indistinguishable from a
 * real Postbox webhook downstream of the dispatcher. Therefore:
 *
 *  - PERM_SIMULATE_POSTBOX_EVENT (ADMIN+ only).
 *  - Listed in `Permission.DANGEROUS_PERMISSIONS` so
 *    `StaffEndpointSecurityTest` enforces a `reason` field on the
 *    request DTO at PR time — operator must justify the mutation.
 *    PR-23 review-fix MED-3: there's no runtime "dangerous-write
 *    logger" framework — audit logging is the controller's explicit
 *    `auditService.log(...)` call below, not framework-applied.
 *  - Every successful simulation logs a structured AuditEvent with
 *    the actor, target messageId, event type, and operator reason —
 *    forensic trail.
 *
 * Open / Click consent gating (PR-23 review-fix HIGH-3): simulating
 * Open or Click for a recipient whose ANALYTICS consent is NOT FULL
 * routes through the same gate as a real webhook
 * (`EmailEngagementService.recordIfConsented`) and silently drops the
 * engagement row — Invariant 1 of email-templating.md. The simulation
 * returns 200 + `dedupHit=false` REGARDLESS, which can mislead an
 * operator into believing the engagement row was written. To verify
 * an Open/Click handler change end-to-end, simulate against a
 * delivery row whose user has FULL analytics consent (or check
 * `email_engagement_events` directly after simulation).
 *  - Idempotency via the existing dedup table (eventKey =
 *    `messageId:eventType:occurredAtMs`); a re-simulation with the
 *    same key returns 204 silently because the dedup row insert
 *    fails with a DataIntegrityViolation that the controller maps
 *    to "already processed" (matches real-webhook-replay behaviour).
 *
 * The endpoint requires the `providerMessageId` to belong to a real
 * `notification_delivery` row. This guards against synthesizing events
 * for arbitrary messageIds (which would still be safe — the dispatcher's
 * downstream handlers no-op on unknown messageIds — but provides a clear
 * "this is a real delivery you're operating on" sanity check).
 */
@RestController
@RequestMapping("/api/v1/admin/postbox")
@PreAuthorize("hasAuthority('PERM_SIMULATE_POSTBOX_EVENT')")
class PostboxSimulateController(
    private val simulateService: PostboxSimulateService,
    private val auditService: AuditService,
    private val objectMapper: ObjectMapper,
    private val clock: Clock,
) {
    private val log = LoggerFactory.getLogger(PostboxSimulateController::class.java)

    @PostMapping("/simulate-event")
    fun simulate(
        @Valid @RequestBody request: SimulateEventRequest,
        @AuthenticationPrincipal actor: User,
    ): ResponseEntity<ApiResponse<Unit>> {
        // PR-23 review-fix MED-2: case-insensitive whitelist match. The
        // downstream dispatcher uses eventType.lowercase() in its when
        // arms, so a `bounce` from the operator would have routed correctly
        // — failing them at the controller's case-sensitive check is
        // ergonomic friction with no security or correctness benefit.
        // Normalise to canonical PascalCase form for the dispatcher call.
        val operatorInput = request.eventType.trim()
        val normalised = SUPPORTED_EVENT_TYPES.find { it.equals(operatorInput, ignoreCase = true) }
            ?: throw BusinessRuleException(
                "Unsupported eventType '$operatorInput'. Allowed: ${SUPPORTED_EVENT_TYPES.joinToString(", ")}",
            )

        // PR-23 review-fix HIGH-2: bound occurredAt to ±7d of now. A
        // far-future timestamp would (a) stamp delivery.sentAt with a
        // year-2099 instant that pollutes the canary lag histogram with
        // 73-year buckets, and (b) survive in the dedup table well past
        // any sane retention window. The 7d bound matches the dedup TTL
        // (PostboxWebhookController.DEDUP_TTL_DAYS) so any allowed
        // occurredAt is also a valid eventKey lifetime anchor.
        if (request.occurredAt != null) {
            val skew = Duration.between(clock.instant(), request.occurredAt).abs()
            if (skew > Duration.ofDays(7)) {
                throw BusinessRuleException(
                    "occurredAt must be within ±7 days of now (got skew of ${skew.toDays()}d)",
                )
            }
        }

        val result = simulateService.simulate(
            providerMessageId = request.providerMessageId,
            eventType = normalised,
            occurredAtOverride = request.occurredAt,
            bodyBuilder = { recipientEmail, occurredAt ->
                synthesizeEventBody(request.providerMessageId, normalised, occurredAt, recipientEmail)
            },
        )

        // Audit AFTER dispatch so a failed dispatch doesn't leave a
        // misleading "successful simulation" entry in the trail.
        // PR-23: dangerous-write per Permission.DANGEROUS_PERMISSIONS;
        // dangerous-write logger captures the actor + payload.
        auditService.log(
            action = "POSTBOX_EVENT_SIMULATED",
            actorId = actor.id,
            entityType = "EMAIL_DELIVERY",
            entityId = request.providerMessageId,
            metadata = objectMapper.writeValueAsString(
                mapOf(
                    "eventType" to normalised,
                    "occurredAt" to result.occurredAt.toString(),
                    "recipient" to result.recipient,
                    "dedupHit" to result.dedupHit,
                ),
            ),
            // PR-23 review-fix BLOCKER: capture operator-supplied reason
            // on the audit row so post-incident "why was this done"
            // queries can answer.
            reason = request.reason,
        )

        log.warn(
            "postbox.simulate: actor={} simulated eventType={} on providerMessageId={} (recipient={}, dedupHit={})",
            actor.id,
            normalised,
            request.providerMessageId,
            result.recipient,
            result.dedupHit,
        )

        return ResponseEntity.ok(ApiResponse.success(Unit))
    }

    /**
     * Build a minimal Postbox-shape event body for the requested type. The
     * dispatcher's downstream extractors (extractFailureReason,
     * extractContactList, extractDelayDetails, extractClickUrl) are tolerant
     * of missing fields — they default to safe values. We populate the
     * fields that produce the most realistic downstream behaviour for each
     * type, matching the production wire shape in [PostboxWebhookFixtures]
     * (test fixture).
     */
    private fun synthesizeEventBody(
        providerMessageId: String,
        eventType: String,
        occurredAt: Instant,
        recipientEmail: String,
    ): JsonNode {
        val ts = occurredAt.toString()
        val json = when (eventType.lowercase()) {
            "bounce" -> """{
                "providerMessageId": "$providerMessageId", "eventType": "Bounce",
                "occurredAt": "$ts",
                "mail": { "messageId": "$providerMessageId", "timestamp": "$ts" },
                "bounce": {
                  "bounceType": "Permanent", "bounceSubType": "Undetermined", "timestamp": "$ts",
                  "bouncedRecipients": [{
                    "emailAddress": "$recipientEmail", "action": "failed", "status": "5.1.1",
                    "diagnosticCode": "smtp; 550 5.1.1 SIMULATED — admin POSTbox-simulate"
                  }]
                }
            }"""
            "complaint" -> """{
                "providerMessageId": "$providerMessageId", "eventType": "Complaint",
                "occurredAt": "$ts",
                "mail": { "messageId": "$providerMessageId", "timestamp": "$ts" },
                "complaint": {
                  "complainedRecipients": [{ "emailAddress": "$recipientEmail" }],
                  "timestamp": "$ts", "complaintFeedbackType": "abuse"
                }
            }"""
            "delivery" -> """{
                "providerMessageId": "$providerMessageId", "eventType": "Delivery",
                "occurredAt": "$ts",
                "mail": { "messageId": "$providerMessageId", "timestamp": "$ts" },
                "delivery": {
                  "timestamp": "$ts", "processingTimeMillis": 0,
                  "recipients": ["$recipientEmail"], "smtpResponse": "250 2.0.0 OK SIMULATED"
                }
            }"""
            "open" -> """{
                "providerMessageId": "$providerMessageId", "eventType": "Open",
                "occurredAt": "$ts",
                "mail": { "messageId": "$providerMessageId", "timestamp": "$ts" },
                "open": { "timestamp": "$ts", "userAgent": "SIMULATED", "ipAddress": "0.0.0.0" }
            }"""
            "click" -> """{
                "providerMessageId": "$providerMessageId", "eventType": "Click",
                "occurredAt": "$ts",
                "mail": { "messageId": "$providerMessageId", "timestamp": "$ts" },
                "click": {
                  "timestamp": "$ts", "userAgent": "SIMULATED", "ipAddress": "0.0.0.0",
                  "link": "https://qleex.com/simulated-click"
                }
            }"""
            "unsubscribe" -> """{
                "providerMessageId": "$providerMessageId", "eventType": "Unsubscribe",
                "occurredAt": "$ts",
                "mail": { "messageId": "$providerMessageId", "timestamp": "$ts" },
                "subscription": {
                  "contactList": "rebook-reminders", "timestamp": "$ts",
                  "source": "SIMULATED"
                }
            }"""
            "deliverydelay" -> """{
                "providerMessageId": "$providerMessageId", "eventType": "DeliveryDelay",
                "occurredAt": "$ts",
                "mail": { "messageId": "$providerMessageId", "timestamp": "$ts" },
                "deliveryDelay": {
                  "timestamp": "$ts", "delayType": "GeneralFailure",
                  "expirationTime": "$ts",
                  "delayedRecipients": [{
                    "emailAddress": "$recipientEmail", "status": "4.4.7",
                    "diagnosticCode": "smtp; 421 4.4.7 SIMULATED"
                  }]
                }
            }"""
            "send" -> """{
                "providerMessageId": "$providerMessageId", "eventType": "Send",
                "occurredAt": "$ts",
                "mail": { "messageId": "$providerMessageId", "timestamp": "$ts" }
            }"""
            // PR-23 review-fix LOW-1: dead branch — `simulate()` filters
            // through SUPPORTED_EVENT_TYPES (case-insensitive) before
            // reaching this synthesis call, and the `when` arms above
            // cover every entry. error() flags reaching this as a
            // programming-invariant violation rather than a business
            // constraint (which BusinessRuleException would imply).
            else -> error("unreachable: eventType=$eventType not in SUPPORTED_EVENT_TYPES — caller failed to filter")
        }
        return objectMapper.readTree(json)
    }

    companion object {
        // Whitelist of the 8 event types the dispatcher knows how to handle.
        // Match Postbox's documented event types per
        // `yandex.cloud/en/docs/postbox/concepts/notification`.
        // Case-sensitive — must match the exact token used in
        // PostboxWebhookEventDispatcher.dispatch's `when` arm.
        val SUPPORTED_EVENT_TYPES: Set<String> = setOf(
            "Bounce", "Complaint", "Delivery", "Open", "Click",
            "Unsubscribe", "DeliveryDelay", "Send",
        )
    }
}

/**
 * PR-23 §13.6 simulate-event request body.
 *
 *  - `providerMessageId` — must match an existing notification_delivery row.
 *    This is the same column the real Postbox webhook keys on.
 *  - `eventType` — one of the 8 supported types. Case-sensitive (matches
 *    Postbox wire form).
 *  - `occurredAt` — optional; defaults to clock.now() when omitted. Useful
 *    for testing the lag-tracking path (see PR-20 canary lag) — pass an
 *    instant N seconds before now to simulate an N-second canary lag.
 */
data class SimulateEventRequest(
    @field:NotBlank
    val providerMessageId: String,
    @field:NotBlank
    val eventType: String,
    val occurredAt: Instant? = null,
    /**
     * PR-23 review-fix BLOCKER: every DANGEROUS_PERMISSIONS endpoint MUST
     * accept an operator-supplied `reason` so the audit row carries
     * justification for the mutation. `StaffEndpointSecurityTest` enforces
     * the contract reflectively across all controllers gated on a permission
     * in `Permission.DANGEROUS_PERMISSIONS`. A simulated Bounce that adds a
     * real user to the suppression list with no operator reason in the
     * audit trail leaves "why was this done" unanswerable post-incident.
     */
    @field:jakarta.validation.constraints.Size(max = 500)
    val reason: String? = null,
)
