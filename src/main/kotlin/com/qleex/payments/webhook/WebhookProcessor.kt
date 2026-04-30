package com.qleex.payments.webhook

import com.qleex.common.scheduling.FailureMode
import com.qleex.common.scheduling.JobCategory
import com.qleex.common.scheduling.JobConfig
import com.qleex.common.scheduling.ScheduledJobExecutor
import com.qleex.payments.DeviceTrustService
import com.qleex.payments.PaymentService
import com.qleex.payments.SavedPaymentMethodService
import com.qleex.payments.enums.PaymentStatus
import com.qleex.payments.provider.PaymentProviderPort
import com.qleex.payments.provider.TBankProperties
import com.qleex.payments.repository.CardBindingIntentRepository
import com.qleex.payments.repository.PaymentReconfirmationIntentRepository
import com.qleex.payments.repository.PaymentRepository
import io.micrometer.core.instrument.MeterRegistry
import org.slf4j.LoggerFactory
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate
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
    private val executor: ScheduledJobExecutor,
    private val savedPaymentMethodService: SavedPaymentMethodService,
    private val deviceTrustService: DeviceTrustService,
    private val cardBindingIntentRepository: CardBindingIntentRepository,
    private val reconfirmationIntentRepository: PaymentReconfirmationIntentRepository,
    private val tBankNormalizer: TBankNotificationNormalizer,
    private val tBankProperties: TBankProperties,
    transactionManager: PlatformTransactionManager,
) {
    private val txTemplate = TransactionTemplate(transactionManager)
    private val log = LoggerFactory.getLogger(javaClass)

    companion object {
        const val MAX_ATTEMPTS = 5
    }

    @Scheduled(fixedDelayString = "\${app.payments.webhook-processor-interval:5000}")
    fun processWebhooks() {
        executor.execute(
            JobConfig(
                name = "webhook-processor",
                lockLease = Duration.ofSeconds(25),
                jobCategory = JobCategory.PAYMENT,
                batchSize = 50,
                failureMode = FailureMode.CONTINUE_PER_ITEM,
            ),
        ) {
            val events = webhookEventRepository.findReadyForProcessing(Instant.now())
            if (events.isEmpty()) return@execute

            events.forEach { event ->
                try {
                    when (event.source) {
                        "TBANK" -> processTBankEvent(event)
                        else -> {
                            log.warn("Unsupported webhook source '{}', event={}, externalId={}", event.source, event.id, event.externalId)
                            meterRegistry.counter("webhook.unsupported_source", "source", event.source).increment()
                        }
                    }
                    event.processedAt = Instant.now()
                    event.error = null
                    meterRegistry.counter("webhook.processed", "source", event.source).increment()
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
                txTemplate.executeWithoutResult { webhookEventRepository.save(event) }
            }
        }
    }

    // ── T-Bank event processing (idempotent state machine) ──

    private fun processTBankEvent(event: WebhookEvent) {
        val externalId = event.externalId ?: run {
            log.debug("T-Bank webhook event {} has no externalId, skipping", event.id)
            return
        }

        txTemplate.execute {
            processTBankEventInTransaction(event, externalId)
        }
    }

    private fun processTBankEventInTransaction(event: WebhookEvent, externalId: String) {
        val payment = paymentRepository.findByExternalIdForUpdate(externalId)
        if (payment == null) {
            log.warn("T-Bank webhook: payment not found for PaymentId {}", externalId)
            return
        }

        // Parse raw status from the stored eventType
        val rawStatus = event.eventType.removePrefix("tbank.").uppercase()

        // Persist raw status for debugging
        payment.providerRawStatus = rawStatus
        // Parse payload fields (errorCode, card info, amount)
        var notificationAmountKopecks: Long? = null
        runCatching {
            val fields = com.qleex.payments.webhook.parsePayloadFields(event.payload)
            payment.providerLastErrorCode = fields["ErrorCode"]?.toString()
            notificationAmountKopecks = (fields["Amount"] as? Number)?.toLong()

            // Extract RebillId / card info from notification for saved cards
            val rebillId = fields["RebillId"]?.toString()
            val cardId = (fields["CardId"] as? Number)?.toLong()
            val pan = fields["Pan"]?.toString()
            val expDate = fields["ExpDate"]?.toString()

            handleTBankCardSaving(payment, rebillId, cardId, pan, expDate)
        }

        val currentStatus = payment.status

        when (event.eventType) {
            "tbank.authorized" -> {
                when (currentStatus) {
                    PaymentStatus.CREATING, PaymentStatus.PENDING -> {
                        payment.status = PaymentStatus.AUTHORIZED
                        payment.holdExpiresAt = payment.holdExpiresAt
                            ?: Instant.now().plus(tBankProperties.holdDurationDays.toLong(), ChronoUnit.DAYS)
                        payment.updatedAt = Instant.now()
                        paymentRepository.save(payment)
                        log.info("T-Bank: payment {} → AUTHORIZED (holdExpiresAt={})", externalId, payment.holdExpiresAt)
                        meterRegistry.counter("payments.authorized").increment()
                    }
                    PaymentStatus.AUTHORIZED, PaymentStatus.CAPTURED, PaymentStatus.REFUNDED -> {
                        // No-op: duplicate or out-of-order
                        paymentRepository.save(payment) // persist raw status
                        log.debug("T-Bank: AUTHORIZED no-op for payment {} (current={})", externalId, currentStatus)
                    }
                    else -> {
                        paymentRepository.save(payment)
                        log.debug("T-Bank: AUTHORIZED ignored for payment {} (current={})", externalId, currentStatus)
                    }
                }
            }
            // CONFIRMING is a transient T-Bank status that may arrive
            // between AUTHORIZED and CONFIRMED for two-stage payments.
            // Treat identically to CONFIRMED — capture the funds. If a
            // subsequent CONFIRMED arrives, the handler is idempotent
            // (markDepositCaptured + status=CAPTURED already-CAPTURED
            // path falls through to no-op). Without this case, a payment
            // could get stuck in AUTHORIZED if T-Bank never delivers
            // the trailing CONFIRMED webhook for any reason.
            "tbank.confirming",
            "tbank.confirmed" -> {
                when (currentStatus) {
                    PaymentStatus.CREATING, PaymentStatus.PENDING -> {
                        // One-stage payment: skip AUTHORIZED, go directly to CAPTURED
                        paymentService.markDepositCaptured(externalId, notificationAmountKopecks)
                        payment.providerRawStatus = rawStatus
                        paymentRepository.save(payment)
                        log.info("T-Bank: payment {} → CAPTURED (one-stage, skip AUTHORIZED)", externalId)
                        handleReconfirmationCompletion(payment)
                    }
                    PaymentStatus.AUTHORIZED -> {
                        // Normal two-stage capture confirmation
                        paymentService.markDepositCaptured(externalId, notificationAmountKopecks)
                        payment.providerRawStatus = rawStatus
                        paymentRepository.save(payment)
                        log.info("T-Bank: payment {} → CAPTURED (capture confirmation)", externalId)
                        handleReconfirmationCompletion(payment)
                    }
                    PaymentStatus.CAPTURED, PaymentStatus.REFUNDED -> {
                        // No-op: duplicate
                        paymentRepository.save(payment)
                        log.debug("T-Bank: CONFIRMED no-op for payment {} (already {})", externalId, currentStatus)
                    }
                    else -> {
                        paymentRepository.save(payment)
                        log.debug("T-Bank: CONFIRMED ignored for payment {} (current={})", externalId, currentStatus)
                    }
                }
            }
            "tbank.canceled" -> {
                if (currentStatus !in listOf(PaymentStatus.CAPTURED, PaymentStatus.REFUNDED)) {
                    payment.status = PaymentStatus.CANCELED
                    payment.updatedAt = Instant.now()
                    paymentRepository.save(payment)
                    log.info("T-Bank: payment {} → CANCELED (raw={})", externalId, rawStatus)

                    // Handle reconfirmation failure
                    payment.reconfirmationIntent?.let { intent ->
                        if (intent.status == "PENDING") {
                            intent.status = "FAILED"
                            intent.updatedAt = Instant.now()
                            reconfirmationIntentRepository.save(intent)
                        }
                    }
                } else {
                    paymentRepository.save(payment) // persist raw status
                    log.debug("T-Bank: canceled no-op for payment {} (already {})", externalId, currentStatus)
                }
            }
            "tbank.refunded" -> {
                if (currentStatus !in listOf(PaymentStatus.REFUNDED)) {
                    payment.status = PaymentStatus.REFUNDED
                    payment.updatedAt = Instant.now()
                    paymentRepository.save(payment)
                    log.info("T-Bank: payment {} → REFUNDED", externalId)
                } else {
                    paymentRepository.save(payment)
                }
            }
            "tbank.partial_refunded" -> {
                // Payment still alive — keep as CAPTURED, persist raw status for reconciliation
                paymentRepository.save(payment)
                log.info("T-Bank: payment {} partial refund (raw={})", externalId, rawStatus)
            }
            else -> {
                // Intermediate statuses (tbank.new, tbank.form_showed, etc.)
                paymentRepository.save(payment) // persist raw status
                log.debug("T-Bank: unhandled event type '{}' for payment {}", event.eventType, externalId)
            }
        }
    }

    /**
     * Save RebillId from AUTHORIZED notification when Recurrent=Y was requested on parent payment.
     */
    private fun handleTBankCardSaving(
        payment: com.qleex.payments.entity.Payment,
        rebillId: String?,
        cardId: Long?,
        pan: String?,
        expDate: String?,
    ) {
        if (rebillId == null || !payment.savePaymentMethodRequested) return
        if (payment.status != PaymentStatus.CREATING && payment.status != PaymentStatus.PENDING) return

        val userId = payment.booking.client.id ?: return

        try {
            savedPaymentMethodService.saveFromTBankNotification(
                userId = userId,
                user = payment.booking.client,
                rebillId = rebillId,
                cardId = cardId?.toString(),
                pan = pan,
                expDate = expDate,
                deviceId = payment.deviceId,
            )
            log.info("T-Bank: saved payment method (RebillId) from AUTHORIZED notification for payment {}", payment.id)
        } catch (e: Exception) {
            log.warn("T-Bank: failed to save payment method from notification for payment {}: {}", payment.id, e.message)
        }
    }

    private fun handleReconfirmationCompletion(payment: com.qleex.payments.entity.Payment) {
        val intent = payment.reconfirmationIntent ?: return
        if (intent.status != "PENDING") return

        intent.status = "COMPLETED"
        intent.completedAt = Instant.now()
        intent.updatedAt = Instant.now()
        reconfirmationIntentRepository.save(intent)

        // Mark device as trusted
        val deviceId = intent.deviceId ?: return
        val userId = intent.user.id ?: return
        try {
            deviceTrustService.markTrustedAfterReconfirmation(userId, deviceId)
            log.info("Webhook: device {} of user {} marked trusted after reconfirmation", deviceId, userId)
        } catch (e: Exception) {
            log.warn("Failed to mark device trusted after reconfirmation: {}", e.message)
        }
    }
}

/**
 * Parse webhook payload JSON into a Map for field extraction.
 * Package-level function used by WebhookProcessor.
 */
internal fun parsePayloadFields(payload: String): Map<String, Any?> = try {
    @Suppress("UNCHECKED_CAST")
    tools.jackson.databind.json.JsonMapper.builder().build()
        .readValue(payload, Map::class.java) as Map<String, Any?>
} catch (e: Exception) {
    emptyMap()
}
