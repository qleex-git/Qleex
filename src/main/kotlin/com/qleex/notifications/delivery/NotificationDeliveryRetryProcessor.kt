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
import java.time.Duration
import java.time.Instant

@Component
class NotificationDeliveryRetryProcessor(
    private val deliveryRepository: NotificationDeliveryRepository,
    private val emailDeliveryService: EmailDeliveryService,
    private val smsDeliveryService: SmsDeliveryService,
    private val meterRegistry: MeterRegistry,
    private val executor: ScheduledJobExecutor,
) {
    private val log = LoggerFactory.getLogger(NotificationDeliveryRetryProcessor::class.java)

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
            val retryable = deliveryRepository.findRetryable(Instant.now(), PageRequest.of(0, 50))
            if (retryable.isEmpty()) return@execute

            log.debug("Processing {} notification delivery retries", retryable.size)
            for (delivery in retryable) {
                retryDelivery(delivery)
            }
        }
    }

    private fun retryDelivery(delivery: NotificationDelivery) {
        val result = when (delivery.channel) {
            NotificationChannel.EMAIL -> emailDeliveryService.send(
                to = delivery.recipient,
                subject = "Qleex",  // retry uses minimal subject (content already sent)
                htmlBody = "",
                plainBody = "",
                eventType = delivery.eventType,
            )
            NotificationChannel.SMS -> smsDeliveryService.send(
                to = delivery.recipient,
                text = "",
                eventType = delivery.eventType,
            )
            NotificationChannel.PUSH -> {
                // Push retries are handled per-endpoint by PushDeliveryOrchestrator;
                // mark delivery-level retry as permanently failed (payload not stored)
                delivery.status = DeliveryStatus.FAILED
                delivery.failedAt = Instant.now()
                delivery.nextRetryAt = null
                deliveryRepository.save(delivery)
                return
            }
            else -> return
        }

        delivery.attempts++

        when (result) {
            is DeliveryResult.Sent -> {
                delivery.status = DeliveryStatus.SENT
                delivery.providerMessageId = result.providerMessageId
                delivery.sentAt = Instant.now()
                delivery.nextRetryAt = null
                log.info(
                    "notification.retry.success: channel={}, eventType={}, recipient={}, attempts={}",
                    delivery.channel, delivery.eventType, PiiMasker.maskRecipient(delivery.recipient), delivery.attempts,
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
                    delivery.failedAt = Instant.now()
                    delivery.nextRetryAt = null
                    log.warn(
                        "notification.retry.failed_permanently: channel={}, eventType={}, recipient={}, attempts={}, class={}",
                        delivery.channel, delivery.eventType, PiiMasker.maskRecipient(delivery.recipient),
                        delivery.attempts, result.failureClass,
                    )
                } else {
                    delivery.nextRetryAt = BookingEmailSmsNotificationHandler.calculateNextRetry(delivery.attempts)
                    log.info(
                        "notification.retry.will_retry: channel={}, eventType={}, recipient={}, attempts={}, nextRetry={}",
                        delivery.channel, delivery.eventType, PiiMasker.maskRecipient(delivery.recipient),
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
}
