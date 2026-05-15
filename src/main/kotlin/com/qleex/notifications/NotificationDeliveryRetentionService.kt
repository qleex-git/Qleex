package com.qleex.notifications

import com.qleex.notifications.repository.NotificationDeliveryRepository
import io.micrometer.core.instrument.MeterRegistry
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Clock
import java.time.Duration

/**
 * PR-29 §7.7 — PII retention for stored email/SMS bodies in
 * `notification_deliveries`.
 *
 * Background. F47 persists rendered content (`subject`, `html_body`,
 * `plain_body`, `text_body`) on the delivery row at first-attempt time
 * so the [com.qleex.notifications.delivery.NotificationDeliveryRetryProcessor]
 * can re-dispatch the same message on subsequent attempts. After a row
 * reaches a terminal state (SENT or FAILED) the body persists forever
 * with no functional caller — but the row itself remains operationally
 * useful (status, attempts, timestamps, eventType, recipient surface
 * the "did the user get this" question via the §13.2 archive endpoint).
 *
 * 152-ФЗ data-minimisation principle: keep PII no longer than necessary
 * for the original purpose. Once retry is impossible (terminal state)
 * and operator forensic windows have lapsed, scrub the bodies.
 *
 * Retention windows (matching the plan §7.7 recommendation):
 *
 *   SENT   → scrub bodies after 90 days from `sentAt`
 *   FAILED → scrub bodies after 30 days from `failedAt`
 *   PENDING → never scrubbed (retry processor needs the body — a
 *             stuck-PENDING row is a bug to investigate, not data
 *             to scrub)
 *
 * Scrub semantics. The row stays. Only the body columns become NULL.
 * Status, attempts, failureClass, errorMessage, sentAt/failedAt,
 * eventType, recipient — all preserved. The §13.2 archive endpoint
 * surfaces the metadata as before; only the body fields read NULL.
 *
 * Idempotency. The repository UPDATE has a `body IS NOT NULL` guard,
 * so re-running the scrubber on already-scrubbed rows touches zero
 * rows. Safe to invoke as often as the cron fires (and the metric
 * counter never inflates from no-op runs).
 *
 * `@Transactional` (no readOnly) — modifying queries write. Each call
 * (one per status branch) opens its own TX so a long-running first
 * branch doesn't lock rows the second branch needs to update.
 */
@Service
class NotificationDeliveryRetentionService(
    private val repository: NotificationDeliveryRepository,
    private val meterRegistry: MeterRegistry,
    private val clock: Clock,
) {
    private val log = LoggerFactory.getLogger(NotificationDeliveryRetentionService::class.java)

    @Transactional
    fun scrubSentBodies(): Int {
        val cutoff = clock.instant().minus(SENT_RETENTION)
        val scrubbed = repository.scrubBodiesForSentBefore(cutoff)
        if (scrubbed > 0) {
            log.info("[notification-delivery-retention] scrubbed {} SENT bodies older than {}", scrubbed, cutoff)
            meterRegistry.counter(METRIC_SCRUBBED, "status", "SENT").increment(scrubbed.toDouble())
        }
        return scrubbed
    }

    @Transactional
    fun scrubFailedBodies(): Int {
        val cutoff = clock.instant().minus(FAILED_RETENTION)
        val scrubbed = repository.scrubBodiesForFailedBefore(cutoff)
        if (scrubbed > 0) {
            log.info("[notification-delivery-retention] scrubbed {} FAILED bodies older than {}", scrubbed, cutoff)
            meterRegistry.counter(METRIC_SCRUBBED, "status", "FAILED").increment(scrubbed.toDouble())
        }
        return scrubbed
    }

    companion object {
        const val METRIC_SCRUBBED = "notification.delivery.retention.scrubbed"

        // Centralised constants. Match the values referenced in the
        // plan §7.7 KDoc + the repository query comments — drift in
        // one place fails the test that pins both.
        val SENT_RETENTION: Duration = Duration.ofDays(90)
        val FAILED_RETENTION: Duration = Duration.ofDays(30)
    }
}
