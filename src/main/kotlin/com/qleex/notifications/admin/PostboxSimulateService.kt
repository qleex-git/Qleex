package com.qleex.notifications.admin

import com.qleex.common.exception.NotFoundException
import com.qleex.notifications.repository.NotificationDeliveryRepository
import com.qleex.notifications.transport.postbox.PostboxWebhookEventDispatcher
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.stereotype.Service
import tools.jackson.databind.JsonNode
import java.time.Clock
import java.time.Duration
import java.time.Instant

/**
 * PR-23 §13.6 — service layer for the admin Postbox event simulator.
 * Extracted from [PostboxSimulateController] per ArchUnit's
 * "controllers must not depend on repositories directly" rule.
 *
 * Two responsibilities:
 *  1. Look up the [com.qleex.notifications.entity.NotificationDelivery]
 *     row to verify the providerMessageId is real (NotFoundException
 *     when not — the caller maps that to 404).
 *  2. Invoke [PostboxWebhookEventDispatcher.dispatch] with a synthesized
 *     event body. Catches the dedup-PK [DataIntegrityViolationException]
 *     and treats it as a successful no-op (matches the real-webhook
 *     controller's silent dedup behaviour — 204 instead of 500).
 *
 * Returns the delivery's recipient email so the controller can include
 * it in the audit row without needing its own repository lookup.
 */
@Service
class PostboxSimulateService(
    private val deliveryRepository: NotificationDeliveryRepository,
    private val dispatcher: PostboxWebhookEventDispatcher,
    private val clock: Clock,
) {
    data class SimulateResult(val recipient: String, val occurredAt: Instant, val dedupHit: Boolean)

    fun simulate(
        providerMessageId: String,
        eventType: String,
        occurredAtOverride: Instant?,
        bodyBuilder: (recipientEmail: String, occurredAt: Instant) -> JsonNode,
    ): SimulateResult {
        // Sanity: the messageId must belong to a real delivery row. The
        // downstream handlers no-op on unknown messageIds, but rejecting
        // here prevents typo-driven simulations against a non-existent
        // row that the operator would mistake for "the simulation
        // didn't fire".
        val delivery = deliveryRepository.findFirstByProviderMessageId(providerMessageId)
            ?: throw NotFoundException(
                "No notification_delivery row for providerMessageId='$providerMessageId'. " +
                    "Simulation requires a real delivery row.",
            )

        val now = Instant.now(clock)
        val occurredAt = occurredAtOverride ?: now
        // 7-day dedup retention — matches PostboxWebhookController's setting.
        val cleanupAfter = now.plus(Duration.ofDays(7))
        val eventKey = "$providerMessageId:$eventType:${occurredAt.toEpochMilli()}"
        val body = bodyBuilder(delivery.recipient, occurredAt)

        var dedupHit = false
        try {
            dispatcher.dispatch(
                eventKey = eventKey,
                providerMessageId = providerMessageId,
                eventType = eventType,
                occurredAt = occurredAt,
                cleanupAfter = cleanupAfter,
                body = body,
            )
        } catch (e: DataIntegrityViolationException) {
            // Dedup row already exists — same eventKey was simulated/received
            // before. Match real-webhook semantics (controller returns 204
            // silently on dedup hit) so a re-run of the same simulation
            // doesn't surface as a different error than the original.
            dedupHit = true
        }
        return SimulateResult(delivery.recipient, occurredAt, dedupHit)
    }
}
