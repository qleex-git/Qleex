package com.qleex.common.outbox

import com.qleex.retention.RetentionPolicy
import org.springframework.beans.factory.annotation.Value
import org.springframework.stereotype.Component
import java.time.Instant
import java.time.temporal.ChronoUnit

/**
 * F82 — retention for processed `outbox_events`.
 *
 * Even after `processed_at` is set, payloads (e.g. `BookingNotificationData`
 * with client names, master details, booking timestamps) remain in the
 * table indefinitely. Under 152-ФЗ that is unbounded PII retention with
 * no operational rationale once downstream notifications have fired.
 *
 * Dead-lettered rows (F74) are intentionally NOT cleaned up here — they
 * retain forensic value for ops triage.
 *
 * Default window: 30 days (matches the webhook success retention window).
 * Override via `app.outbox.retention.processed-days`.
 */
@Component
class OutboxRetentionPolicy(
    private val repository: OutboxRepository,
    @Value("\${app.outbox.retention.processed-days:30}") private val retentionDays: Long,
) : RetentionPolicy {

    override val name: String = "outbox_events_processed"

    override fun cleanup(now: Instant): Int =
        repository.deleteProcessedOlderThan(now.minus(retentionDays, ChronoUnit.DAYS))
}
