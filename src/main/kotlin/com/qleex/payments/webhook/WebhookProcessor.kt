package com.qleex.payments.webhook

import com.qleex.common.lock.SchedulerLockService
import com.qleex.payments.PaymentService
import com.qleex.payments.enums.PaymentStatus
import com.qleex.payments.provider.PaymentProviderPort
import com.qleex.payments.provider.ProviderPaymentStatus
import com.qleex.payments.repository.PaymentRepository
import io.micrometer.core.instrument.MeterRegistry
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Value
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import java.time.Duration
import java.time.Instant
import java.time.temporal.ChronoUnit

@Component
class WebhookProcessor(
    private val webhookEventRepository: WebhookEventRepository,
    private val paymentRepository: PaymentRepository,
    private val paymentService: PaymentService,
    private val providerPort: PaymentProviderPort,
    private val meterRegistry: MeterRegistry,
    private val schedulerLock: SchedulerLockService,
    @Value("\${app.payments.yookassa.shop-id:}") private val expectedAccountId: String = "",
) {
    private val log = LoggerFactory.getLogger(javaClass)

    companion object {
        const val MAX_ATTEMPTS = 5
    }

    @Scheduled(fixedDelayString = "\${app.payments.webhook-processor-interval:5000}")
    fun processWebhooks() {
        schedulerLock.withLock("webhook-processor", Duration.ofSeconds(25)) {
            val events = webhookEventRepository.findReadyForProcessing(Instant.now())
            if (events.isEmpty()) return@withLock

            events.forEach { event ->
                try {
                    processEvent(event)
                    event.processedAt = Instant.now()
                    event.error = null
                    meterRegistry.counter("webhook.processed").increment()
                } catch (e: PermanentWebhookException) {
                    // Security mismatch — will never fix itself; dead-letter immediately
                    event.processedAt = Instant.now()
                    event.attempts = MAX_ATTEMPTS
                    event.error = e.message?.take(500)
                    log.error(
                        "Webhook permanent failure: event={}, externalId={}, error={}",
                        event.id, event.externalId, e.message
                    )
                    meterRegistry.counter("webhook.permanent_failure").increment()
                } catch (e: Exception) {
                    event.attempts++
                    event.error = e.message?.take(500)

                    if (event.attempts >= MAX_ATTEMPTS) {
                        // Dead-letter: stop retrying, alert needed
                        event.processedAt = Instant.now()
                        log.error(
                            "Webhook dead-letter after {} attempts: event={}, externalId={}, error={}",
                            event.attempts, event.id, event.externalId, e.message
                        )
                        meterRegistry.counter("webhook.dead_letter").increment()
                    } else {
                        // Exponential backoff: 1, 2, 4, 8, 16 minutes
                        val delayMinutes = (1L shl (event.attempts - 1))
                        event.nextRetryAt = Instant.now().plus(delayMinutes, ChronoUnit.MINUTES)
                        log.warn(
                            "Webhook processing failed (attempt {}/{}), retry in {}min: event={}, error={}",
                            event.attempts, MAX_ATTEMPTS, delayMinutes, event.id, e.message
                        )
                        meterRegistry.counter("webhook.failed").increment()
                    }
                }
                webhookEventRepository.save(event)
            }
        }
    }

    private fun processEvent(event: WebhookEvent) {
        val externalId = event.externalId ?: run {
            log.debug("Webhook event {} has no externalId, skipping", event.id)
            return
        }

        when (event.eventType) {
            "payment.succeeded" -> {
                // Defense in depth: verify via API (not from webhook payload)
                val details = providerPort.getPaymentDetails(externalId)
                if (details.status != ProviderPaymentStatus.SUCCEEDED) return

                val payment = paymentRepository.findByExternalId(externalId)
                if (payment == null) {
                    log.warn("Webhook: payment not found for externalId {}", externalId)
                    return
                }

                // Verify amount — STUB sentinel: amountKopecks=0 means skip check
                if (details.amountKopecks != 0 && details.amountKopecks != payment.amountKopecks) {
                    log.error(
                        "SECURITY: amount mismatch for payment {} — expected {} kopecks, got {} from provider",
                        externalId, payment.amountKopecks, details.amountKopecks
                    )
                    meterRegistry.counter("booking.payment.mismatch").increment()
                    throw PermanentWebhookException(
                        "Amount mismatch: expected ${payment.amountKopecks}, got ${details.amountKopecks}"
                    )
                }

                // Verify currency
                if (details.currency != "RUB") {
                    log.error(
                        "SECURITY: unexpected currency {} for payment {}",
                        details.currency, externalId
                    )
                    meterRegistry.counter("booking.payment.mismatch").increment()
                    throw PermanentWebhookException("Unexpected currency: ${details.currency}")
                }

                // Verify recipient.account_id — skip if not available (STUB) or not configured
                if (details.recipientAccountId != null && expectedAccountId.isNotBlank()
                    && details.recipientAccountId != expectedAccountId) {
                    log.error(
                        "SECURITY: recipient account mismatch for payment {} — expected {}, got {}",
                        externalId, expectedAccountId, details.recipientAccountId
                    )
                    meterRegistry.counter("booking.payment.mismatch").increment()
                    throw PermanentWebhookException(
                        "Recipient account mismatch: expected $expectedAccountId, got ${details.recipientAccountId}"
                    )
                }

                // Verify metadata.booking_id — STUB returns empty metadata (null → skip)
                val metaBookingId = details.metadata["booking_id"]
                if (metaBookingId != null && metaBookingId != payment.booking.id.toString()) {
                    log.error(
                        "SECURITY: booking_id mismatch for payment {} — expected {}, got {} from provider metadata",
                        externalId, payment.booking.id, metaBookingId
                    )
                    meterRegistry.counter("booking.payment.mismatch").increment()
                    throw PermanentWebhookException("booking_id mismatch in payment metadata")
                }

                paymentService.markDepositCaptured(externalId)
                log.info("Webhook: payment {} marked CAPTURED", externalId)
            }
            "payment.canceled" -> {
                paymentRepository.findByExternalId(externalId)?.let { payment ->
                    if (payment.status !in listOf(PaymentStatus.CAPTURED, PaymentStatus.REFUNDED)) {
                        payment.status = PaymentStatus.CANCELED
                        payment.updatedAt = Instant.now()
                        paymentRepository.save(payment)
                        log.info("Webhook: payment {} marked CANCELED", externalId)
                    }
                }
            }
            "refund.succeeded" -> {
                // refundDeposit already marks status REFUNDED synchronously; this is a no-op safety net
                log.debug("Webhook: refund.succeeded for externalId {}", externalId)
            }
            else -> {
                log.debug("Webhook: unhandled event type '{}', skipping", event.eventType)
            }
        }
    }
}
