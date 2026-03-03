package com.qleex.payments

import com.qleex.common.lock.SchedulerLockService
import com.qleex.payments.webhook.WebhookEventRepository
import io.micrometer.core.instrument.MeterRegistry
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Value
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import org.springframework.transaction.annotation.Transactional
import java.time.Duration
import java.time.Instant
import java.time.temporal.ChronoUnit

/**
 * Deletes processed webhook events older than the configured retention window.
 * Successfully processed events are deleted after [webhookRetentionDays] days.
 * Dead-letter events (failed permanently) are retained longer ([deadLetterRetentionDays]) for audit purposes.
 */
@Component
class DataRetentionScheduler(
    private val webhookEventRepository: WebhookEventRepository,
    private val schedulerLock: SchedulerLockService,
    private val meterRegistry: MeterRegistry,
    @Value("\${app.payments.retention.webhook-events-days:30}") private val webhookRetentionDays: Long,
    @Value("\${app.payments.retention.dead-letter-days:90}") private val deadLetterRetentionDays: Long,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    @Scheduled(cron = "\${app.payments.retention.cron:0 0 3 * * *}") // 03:00 daily by default
    @Transactional
    fun cleanup() {
        schedulerLock.withLock("data-retention", Duration.ofHours(1)) {
            val now = Instant.now()
            val webhookCutoff = now.minus(webhookRetentionDays, ChronoUnit.DAYS)
            val deadLetterCutoff = now.minus(deadLetterRetentionDays, ChronoUnit.DAYS)

            val deletedSuccess = webhookEventRepository.deleteSuccessfulProcessedBefore(webhookCutoff)
            val deletedDeadLetter = webhookEventRepository.deleteFailedProcessedBefore(deadLetterCutoff)

            if (deletedSuccess > 0 || deletedDeadLetter > 0) {
                log.info(
                    "Data retention: deleted {} successful + {} dead-letter webhook_events",
                    deletedSuccess, deletedDeadLetter
                )
            }

            meterRegistry.counter("cleanup.deleted_count", "table", "webhook_events", "type", "success")
                .increment(deletedSuccess.toDouble())
            meterRegistry.counter("cleanup.deleted_count", "table", "webhook_events", "type", "dead_letter")
                .increment(deletedDeadLetter.toDouble())
        }
    }
}
