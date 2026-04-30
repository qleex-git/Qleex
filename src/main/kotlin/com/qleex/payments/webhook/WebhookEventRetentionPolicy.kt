package com.qleex.payments.webhook

import com.qleex.retention.RetentionPolicy
import io.micrometer.core.instrument.MeterRegistry
import org.springframework.beans.factory.annotation.Value
import org.springframework.stereotype.Component
import java.time.Instant
import java.time.temporal.ChronoUnit

/**
 * Two-bucket retention for `webhook_events`:
 *   - successful (no error): 30 days — PCI-DSS-style operational
 *     evidence window. Default `app.payments.retention.webhook-events-days`.
 *   - dead-letter (error set): 90 days — longer for forensics on
 *     payment failures. Default `app.payments.retention.dead-letter-days`.
 *
 * Both run in one [cleanup] call; the count returned is the sum.
 * Per-bucket Micrometer counters are emitted directly so Grafana can
 * still show success vs dead-letter trends (the
 * `cleanup.deleted_count{policy="webhook_events"}` aggregate from
 * RetentionScheduler is the union; per-bucket detail comes from the
 * `webhook_events.cleanup{type=success|dead_letter}` tags here).
 */
@Component
class WebhookEventRetentionPolicy(
    private val webhookEventRepository: WebhookEventRepository,
    private val meterRegistry: MeterRegistry,
    @Value("\${app.payments.retention.webhook-events-days:30}") private val successRetentionDays: Long,
    @Value("\${app.payments.retention.dead-letter-days:90}") private val deadLetterRetentionDays: Long,
) : RetentionPolicy {

    override val name: String = "webhook_events"

    override fun cleanup(now: Instant): Int {
        val successCutoff = now.minus(successRetentionDays, ChronoUnit.DAYS)
        val deadLetterCutoff = now.minus(deadLetterRetentionDays, ChronoUnit.DAYS)

        val deletedSuccess = webhookEventRepository.deleteSuccessfulProcessedBefore(successCutoff)
        val deletedDeadLetter = webhookEventRepository.deleteFailedProcessedBefore(deadLetterCutoff)

        // Per-bucket detail metrics (preserved from the pre-W3.9
        // DataRetentionScheduler so existing Grafana panels keep working).
        meterRegistry
            .counter("webhook_events.cleanup", "type", "success")
            .increment(deletedSuccess.toDouble())
        meterRegistry
            .counter("webhook_events.cleanup", "type", "dead_letter")
            .increment(deletedDeadLetter.toDouble())

        return deletedSuccess + deletedDeadLetter
    }
}
