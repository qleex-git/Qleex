package com.qleex.notifications.delivery

import com.qleex.common.scheduling.FailureMode
import com.qleex.common.scheduling.JobCategory
import com.qleex.common.scheduling.JobConfig
import com.qleex.common.scheduling.ScheduledJobExecutor
import com.qleex.notifications.contact.PiiMasker
import com.qleex.notifications.entity.NotificationDelivery
import com.qleex.notifications.enums.DeliveryStatus
import com.qleex.notifications.enums.FailureClass
import com.qleex.notifications.enums.NotificationChannel
import com.qleex.notifications.handler.BookingEmailSmsNotificationHandler
import com.qleex.notifications.repository.NotificationDeliveryRepository
import io.micrometer.core.instrument.MeterRegistry
import org.slf4j.LoggerFactory
import org.springframework.data.domain.PageRequest
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import org.springframework.transaction.TransactionDefinition
import org.springframework.transaction.support.TransactionTemplate
import java.time.Clock
import java.time.Duration
import java.time.Instant

@Component
class NotificationDeliveryRetryProcessor(
    private val deliveryRepository: NotificationDeliveryRepository,
    private val emailDeliveryService: EmailDeliveryService,
    private val smsDeliveryService: SmsDeliveryService,
    private val meterRegistry: MeterRegistry,
    private val executor: ScheduledJobExecutor,
    transactionManager: org.springframework.transaction.PlatformTransactionManager,
    // B8 / L1 — injected so retry timing is deterministic in tests. Previously
    // every Instant.now() in this class read the wall clock directly, making
    // the backoff window untestable.
    private val clock: Clock,
) {
    private val log = LoggerFactory.getLogger(NotificationDeliveryRetryProcessor::class.java)

    // Audit-R3 — per-item REQUIRES_NEW so send-result `delivery.save(...)`
    // and the underlying provider call form an atomic unit. Self-invocation
    // from `processRetries` cannot use `@Transactional` (Spring AOP proxy
    // only intercepts external calls), so we go via TransactionTemplate.
    // Each `retryDelivery` invocation runs in its own transaction; a
    // rollback on one item does not abort the rest of the batch
    // (FailureMode.CONTINUE_PER_ITEM).
    private val perItemTx: TransactionTemplate = TransactionTemplate(transactionManager).apply {
        propagationBehavior = TransactionDefinition.PROPAGATION_REQUIRES_NEW
    }

    @Scheduled(fixedDelayString = "\${app.scheduling.notification-retry-delay:30000}")
    fun processRetries() {
        executor.execute(
            JobConfig(
                name = "notification-delivery-retry",
                lockLease = Duration.ofMinutes(4),
                jobCategory = JobCategory.NOTIFICATION,
                batchSize = 50, // declarative — not enforced by executor
                failureMode = FailureMode.CONTINUE_PER_ITEM, // declarative — not enforced by executor
            ),
        ) {
            val retryable = deliveryRepository.findRetryable(Instant.now(clock), PageRequest.of(0, 50))
            if (retryable.isEmpty()) return@execute

            log.debug("Processing {} notification delivery retries", retryable.size)
            for (delivery in retryable) {
                try {
                    perItemTx.executeWithoutResult { retryDelivery(delivery) }
                } catch (e: Exception) {
                    // Per-item rollback. Counter + log; continue to the next
                    // item (FailureMode.CONTINUE_PER_ITEM). A spike in this
                    // counter is the operator signal — every retry-batch
                    // tx failure leaves a PENDING row that the next poll
                    // will pick up at the next `nextRetryAt`.
                    meterRegistry.counter("notification.retry.tx_rollback", "channel", delivery.channel.name).increment()
                    log.warn(
                        "notification.retry.tx_rollback: deliveryId={}, channel={}, cause={}",
                        delivery.id, delivery.channel, e.message,
                    )
                }
            }
        }
    }

    /**
     * F47 long-term: replay the original message from the persisted body
     * stored on the delivery row at first-attempt time (V31 migration). PUSH
     * retries remain delivery-row-marked FAILED — push payloads are still
     * orchestrated per-endpoint and not stored on the delivery.
     *
     * Audit-R3 — transaction boundary is established by the caller via
     * `perItemTx.executeWithoutResult { ... }` (TransactionTemplate),
     * not by an `@Transactional` annotation here. Self-invocation from
     * `processRetries` would bypass Spring's CGLIB proxy, so annotating
     * this method would be a silent no-op. The TransactionTemplate
     * path is the canonical workaround.
     */
    private fun retryDelivery(delivery: NotificationDelivery) {
        when (delivery.channel) {
            NotificationChannel.EMAIL -> retryEmail(delivery)
            NotificationChannel.SMS -> retrySms(delivery)
            NotificationChannel.PUSH -> markPushFailed(delivery)
            else -> markUnsupported(delivery)
        }
    }

    private fun retryEmail(delivery: NotificationDelivery) {
        val subject = delivery.subject
        val htmlBody = delivery.htmlBody
        val plainBody = delivery.plainBody
        if (subject == null || htmlBody == null || plainBody == null) {
            // Pre-V31 row left without persisted content. Same posture as the
            // PUSH path — never dispatch a blank email; mark permanent.
            markMissingContent(delivery, "FAILED_NO_CONTENT")
            return
        }
        // retrySend keeps the persisted delivery.id as Message-ID anchor (so
        // a Postbox event correlates back to THIS row even on retry) and pins
        // ConfigurationSet.TRANSACTIONAL_UNTRACKED — at retry time we don't
        // have a live consent context to re-evaluate, so erring on no-tracking
        // is the conservative choice. Webhook events correlate via
        // providerMessageId, not Message-ID, so reusing the deliveryId is safe.
        // Audit-2026-05-09 follow-up: previously called the deprecated 5-arg
        // send() which generated a fresh random UUID per retry (lost the link
        // back to NotificationDelivery row).
        //
        // requireNotNull guards against the silently-bad fallback path (was:
        // `?: UUID.randomUUID()`). `findRetryable` returns persisted rows from
        // the DB, so id is always populated — null here would be a data
        // integrity violation that we want to surface, not paper over with a
        // synthetic id that breaks downstream correlation. (Phase 4-5 review.)
        val deliveryId = requireNotNull(delivery.id) {
            "NotificationDelivery.id is null for outboxEventId=${delivery.outboxEventId} — data integrity violation; retry would lose webhook correlation"
        }
        val result = emailDeliveryService.retrySend(
            deliveryId = deliveryId,
            recipient = delivery.recipient,
            subject = subject,
            htmlBody = htmlBody,
            plainBody = plainBody,
            eventType = delivery.eventType,
        )
        applyResult(delivery, result)
    }

    private fun retrySms(delivery: NotificationDelivery) {
        val text = delivery.textBody
        if (text == null) {
            markMissingContent(delivery, "FAILED_NO_CONTENT")
            return
        }
        val result = smsDeliveryService.send(delivery.recipient, text, delivery.eventType)
        applyResult(delivery, result)
    }

    private fun applyResult(delivery: NotificationDelivery, result: DeliveryResult) {
        delivery.attempts++
        when (result) {
            is DeliveryResult.Sent -> {
                delivery.status = DeliveryStatus.SENT
                delivery.providerMessageId = result.providerMessageId
                delivery.sentAt = Instant.now(clock)
                delivery.nextRetryAt = null
                log.info(
                    "notification.retry.success: deliveryId={}, channel={}, eventType={}, recipient={}, attempts={}",
                    delivery.id, delivery.channel, delivery.eventType,
                    PiiMasker.maskRecipient(delivery.recipient), delivery.attempts,
                )
            }
            is DeliveryResult.Failed -> {
                delivery.failureClass = result.failureClass
                delivery.errorMessage = result.message
                val isPermanent = result.failureClass == FailureClass.PERMANENT ||
                    result.failureClass == FailureClass.INVALID_RECIPIENT
                val maxReached = delivery.attempts >= delivery.maxAttempts
                val rateLimitedMaxReached = result.failureClass == FailureClass.RATE_LIMITED &&
                    delivery.channel == NotificationChannel.SMS &&
                    delivery.attempts >= 3

                if (isPermanent || maxReached || rateLimitedMaxReached) {
                    delivery.status = DeliveryStatus.FAILED
                    delivery.failedAt = Instant.now(clock)
                    delivery.nextRetryAt = null
                    log.warn(
                        "notification.retry.failed_permanently: deliveryId={}, channel={}, eventType={}, recipient={}, attempts={}, class={}",
                        delivery.id, delivery.channel, delivery.eventType,
                        PiiMasker.maskRecipient(delivery.recipient),
                        delivery.attempts, result.failureClass,
                    )
                } else {
                    delivery.nextRetryAt = BookingEmailSmsNotificationHandler.calculateNextRetry(delivery.attempts, clock)
                    log.info(
                        "notification.retry.will_retry: deliveryId={}, channel={}, eventType={}, recipient={}, attempts={}, nextRetry={}",
                        delivery.id, delivery.channel, delivery.eventType,
                        PiiMasker.maskRecipient(delivery.recipient),
                        delivery.attempts, delivery.nextRetryAt,
                    )
                }
            }
        }
        deliveryRepository.save(delivery)
        meterRegistry.counter(
            "notification.retry",
            "channel", delivery.channel.name,
            "eventType", delivery.eventType,
            "result", delivery.status.name,
        ).increment()
    }

    private fun markMissingContent(delivery: NotificationDelivery, metricLabel: String) {
        delivery.status = DeliveryStatus.FAILED
        delivery.failureClass = FailureClass.PERMANENT
        delivery.errorMessage = "retry-content-not-persisted"
        delivery.failedAt = Instant.now(clock)
        delivery.nextRetryAt = null
        deliveryRepository.save(delivery)
        meterRegistry.counter(
            "notification.retry",
            "channel", delivery.channel.name,
            "eventType", delivery.eventType,
            "result", metricLabel,
        ).increment()
        log.warn(
            "notification.retry.skipped_no_content: deliveryId={}, channel={}, eventType={}, recipient={}",
            delivery.id, delivery.channel, delivery.eventType, PiiMasker.maskRecipient(delivery.recipient),
        )
    }

    private fun markPushFailed(delivery: NotificationDelivery) {
        // Push retries are handled per-endpoint by PushDeliveryOrchestrator;
        // mark delivery-level retry as permanently failed (payload not stored).
        delivery.status = DeliveryStatus.FAILED
        delivery.failedAt = Instant.now(clock)
        delivery.nextRetryAt = null
        deliveryRepository.save(delivery)
        meterRegistry.counter(
            "notification.retry",
            "channel", delivery.channel.name,
            "eventType", delivery.eventType,
            "result", "FAILED_PUSH_NO_PAYLOAD",
        ).increment()
    }

    private fun markUnsupported(delivery: NotificationDelivery) {
        log.warn(
            "notification.retry.unsupported_channel: channel={}, eventType={}",
            delivery.channel, delivery.eventType,
        )
    }
}
