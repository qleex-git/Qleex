package com.qleex.notifications.transport.postbox

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import com.qleex.notifications.transport.postbox.PostboxWebhookSignatureVerifier.VerifyResult
import io.micrometer.core.instrument.MeterRegistry
import org.slf4j.LoggerFactory
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestHeader
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController
import java.time.Instant
import java.time.temporal.ChronoUnit

/**
 * Receives Postbox webhook events relayed by **our Cloud Function bridge**, NOT by Postbox
 * directly.
 *
 * Wire format (HMAC + Bearer-style signing identical to Stripe / Postmark conventions):
 *
 *   POST /api/v1/webhooks/postbox-bridge
 *   X-Postbox-Signature: t=1715284200,v1=<hex hmac>
 *   Content-Type: application/json
 *   { "providerMessageId": "...", "eventType": "Bounce", "occurredAt": "...", ...event-specific... }
 *
 * **About the path name** (audit-2026-05-09 VB8): Yandex Postbox does not have a configurable
 * webhook URL. Per
 * [`yandex.cloud/ru/docs/postbox/concepts/notification`](https://yandex.cloud/ru/docs/postbox/concepts/notification)
 * Postbox writes event-notifications **only to Yandex Data Streams (YDS)**; we run a Cloud
 * Function as a YDS-consumer that reads each event, signs it with our HMAC secret, and POSTs
 * it here. Calling this endpoint `/postbox` (the previous name) would have invited a future
 * developer to wire Postbox event-targets here directly — but Postbox has no such target, and
 * the unsigned bytes from a misdirected SDK call would 401-storm. The `-bridge` suffix names
 * the actual contract: this endpoint speaks our bridge's HMAC envelope, not Postbox's wire
 * format.
 *
 * Path lives under the `/api/v1/webhooks/` prefix which `SecurityConfig.kt:118` marks `permitAll`.
 * The Cloud Function bridge cannot present a JWT — the HMAC signature + 5-min replay window
 * IS the authentication. `RateLimitFilter` applies the existing `webhook` budget (300 / min,
 * `RateLimitFilter.kt:110`) which is plenty for Postbox event volume at Qleex scale.
 *
 * Order of operations is the [non-negotiable invariant 2 of the plan][1]:
 *  1. Verify the signature (`PostboxWebhookSignatureVerifier`). Fail with 401 + no body on
 *     missing / malformed / expired-window / mismatched. Constant-time on the comparison
 *     keeps timing oracles harmless.
 *  2. Parse the body (Jackson). Malformed JSON → 400.
 *  3. Compute `eventKey = "{providerMessageId}:{eventType}:{occurredAt}"`. Insert dedup row
 *     atomically — duplicate violates the PK and the `try` falls through to 204 No Content.
 *  4. Dispatch to the per-eventType handler in [PostboxWebhookEventDispatcher].
 *  5. Return 204 No Content on success — Cloud Function takes that as "delivered".
 *
 * [1]: ~/.claude/plans/wobbly-popping-parasol.md (search "Non-negotiable invariants")
 */
@RestController
@RequestMapping("/api/v1/webhooks")
class PostboxWebhookController(
    private val verifier: PostboxWebhookSignatureVerifier,
    private val dedupRepo: NotificationEmailWebhookDedupRepository,
    private val dispatcher: PostboxWebhookEventDispatcher,
    private val objectMapper: ObjectMapper,
    private val meterRegistry: MeterRegistry,
) {
    private val log = LoggerFactory.getLogger(PostboxWebhookController::class.java)

    @PostMapping("/postbox-bridge")
    fun handle(
        @RequestHeader(value = "X-Postbox-Signature", required = false) signatureHeader: String?,
        @RequestBody rawBody: ByteArray,
    ): ResponseEntity<Void> {
        // ── Step 1: signature ──────────────────────────────────────────────────────────
        when (val verifyResult = verifier.verify(signatureHeader, rawBody)) {
            is VerifyResult.Valid -> Unit
            else -> return reject(verifyResult)
        }

        // ── Step 2: body parse ─────────────────────────────────────────────────────────
        val body: JsonNode = try {
            objectMapper.readTree(rawBody)
        } catch (e: Exception) {
            log.warn("Postbox webhook: malformed JSON body: {}", e.message)
            meterRegistry.counter("notification.email.webhook", "result", "malformed_body").increment()
            return ResponseEntity.status(HttpStatus.BAD_REQUEST).build()
        }

        val providerMessageId = body.path("providerMessageId").asText("").ifBlank {
            // Cloud Function bridge normalises Postbox's `messageId` → `providerMessageId`;
            // accept legacy field name as a fallback if the bridge runs an older version.
            body.path("messageId").asText("")
        }
        val eventType = body.path("eventType").asText("")
        val occurredAtStr = body.path("occurredAt").asText("")
        if (providerMessageId.isBlank() || eventType.isBlank() || occurredAtStr.isBlank()) {
            log.warn("Postbox webhook: missing required fields (providerMessageId/eventType/occurredAt)")
            meterRegistry.counter("notification.email.webhook", "result", "missing_fields").increment()
            return ResponseEntity.status(HttpStatus.BAD_REQUEST).build()
        }
        val occurredAt = try {
            Instant.parse(occurredAtStr)
        } catch (_: Exception) {
            log.warn("Postbox webhook: bad occurredAt {}", occurredAtStr)
            meterRegistry.counter("notification.email.webhook", "result", "bad_timestamp").increment()
            return ResponseEntity.status(HttpStatus.BAD_REQUEST).build()
        }

        // ── Step 3: idempotency / dispatch in one transaction ──────────────────────────
        val eventKey = "$providerMessageId:$eventType:${occurredAt.toEpochMilli()}"
        val cleanupAfter = occurredAt.plus(DEDUP_TTL_DAYS, ChronoUnit.DAYS)

        return try {
            dispatcher.dispatch(
                eventKey = eventKey,
                providerMessageId = providerMessageId,
                eventType = eventType,
                occurredAt = occurredAt,
                cleanupAfter = cleanupAfter,
                body = body,
            )
            meterRegistry.counter("notification.email.webhook", "result", "processed", "type", eventType).increment()
            ResponseEntity.noContent().build()
        } catch (e: org.springframework.dao.DataIntegrityViolationException) {
            // Duplicate event_key → primary-key violation → idempotent skip.
            log.debug("Postbox webhook: duplicate event {} ignored", eventKey)
            meterRegistry.counter("notification.email.webhook", "result", "duplicate", "type", eventType).increment()
            ResponseEntity.noContent().build()
        } catch (e: IllegalArgumentException) {
            // Body shape we couldn't reason about — poison event from upstream-format drift or
            // a programming bug in extractFailureReason / recordEngagement. Returning 5xx would
            // make the Cloud Function bridge requeue the same poison event for ≤7 days and
            // generate alert noise. Return 204 (looks like success on the wire) and tag the
            // metric distinctly so ops can chase the bug.
            log.error("Postbox webhook: poison event {} (illegal argument), 204'd to stop requeue", eventKey, e)
            meterRegistry.counter("notification.email.webhook", "result", "poison", "type", eventType).increment()
            ResponseEntity.noContent().build()
        } catch (e: Exception) {
            log.error("Postbox webhook: dispatch failed for event {}", eventKey, e)
            meterRegistry.counter("notification.email.webhook", "result", "error", "type", eventType).increment()
            // 5xx so the Cloud Function bridge requeues — Postbox guarantees ≤7-day redelivery.
            ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR).build()
        }
    }

    private fun reject(reason: VerifyResult): ResponseEntity<Void> {
        // 401 with no body for every signature failure mode. Keeps the surface area attackers
        // can probe minimal — they can't tell missing-header from bad-signature from
        // expired-window. Metric tag DOES distinguish for ops, away from the wire.
        val tag = when (reason) {
            VerifyResult.MissingHeader -> "missing_header"
            VerifyResult.MalformedHeader -> "malformed_header"
            VerifyResult.ReplayWindowExceeded -> "replay_window"
            VerifyResult.SignatureMismatch -> "signature_mismatch"
            VerifyResult.MisconfiguredSecret -> "misconfigured_secret"
            is VerifyResult.Valid -> error("unreachable")
        }
        if (reason == VerifyResult.MisconfiguredSecret) {
            log.error("Postbox webhook: secret not configured — incoming events cannot be verified, ALERT")
        } else {
            log.warn("Postbox webhook: signature rejected ({})", tag)
        }
        meterRegistry.counter("notification.email.webhook", "result", "rejected", "reason", tag).increment()
        return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build()
    }

    companion object {
        const val DEDUP_TTL_DAYS: Long = 7L
    }
}
