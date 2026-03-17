package com.qleex.payments.webhook

import com.qleex.common.lock.SchedulerLockService
import com.qleex.payments.*
import com.qleex.payments.enums.ConsentSource
import com.qleex.payments.enums.PaymentStatus
import com.qleex.payments.provider.PaymentProviderPort
import com.qleex.payments.provider.ProviderPaymentStatus
import com.qleex.payments.provider.TBankProperties
import com.qleex.payments.repository.CardBindingIntentRepository
import com.qleex.payments.repository.PaymentReconfirmationIntentRepository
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
    private val savedPaymentMethodService: SavedPaymentMethodService,
    private val deviceTrustService: DeviceTrustService,
    private val cardBindingIntentRepository: CardBindingIntentRepository,
    private val reconfirmationIntentRepository: PaymentReconfirmationIntentRepository,
    private val tBankNormalizer: TBankNotificationNormalizer,
    private val tBankProperties: TBankProperties,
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
                    when (event.source) {
                        "TBANK" -> processTBankEvent(event)
                        else -> processYooKassaEvent(event)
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
                webhookEventRepository.save(event)
            }
        }
    }

    // ── YooKassa event processing (unchanged logic) ──

    private fun processYooKassaEvent(event: WebhookEvent) {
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

                val result = PaymentVerification.verify(details, payment, expectedAccountId)
                if (!result.ok) {
                    log.error("SECURITY: {} for payment {}", result.error, externalId)
                    meterRegistry.counter("booking.payment.mismatch").increment()
                    throw PermanentWebhookException(result.error!!)
                }

                paymentService.markDepositCaptured(externalId)
                log.info("Webhook: payment {} marked CAPTURED", externalId)

                // Save payment method if requested and provider confirmed
                if (payment.savePaymentMethodRequested) {
                    handleSaveFromPayment(payment)
                }

                // Handle reconfirmation intent → mark device trusted
                handleReconfirmationCompletion(payment)
            }
            "payment.waiting_for_capture" -> {
                val payment = paymentRepository.findByExternalId(externalId)
                if (payment == null) {
                    log.warn("Webhook: payment not found for externalId {}", externalId)
                    return
                }
                if (payment.status == PaymentStatus.AUTHORIZED) return // already handled

                val details = providerPort.getPaymentDetails(externalId)
                if (details.status != ProviderPaymentStatus.WAITING_FOR_CAPTURE) return

                payment.status = PaymentStatus.AUTHORIZED
                payment.holdExpiresAt = details.expiresAt ?: payment.holdExpiresAt
                payment.updatedAt = Instant.now()
                paymentRepository.save(payment)
                log.info("Webhook: payment {} marked AUTHORIZED (waiting_for_capture, holdExpiresAt={})", externalId, payment.holdExpiresAt)
                meterRegistry.counter("payments.authorized").increment()
            }
            "payment.canceled" -> {
                paymentRepository.findByExternalId(externalId)?.let { payment ->
                    if (payment.status !in listOf(PaymentStatus.CAPTURED, PaymentStatus.REFUNDED)) {
                        payment.status = PaymentStatus.CANCELED
                        payment.updatedAt = Instant.now()
                        paymentRepository.save(payment)
                        log.info("Webhook: payment {} marked CANCELED", externalId)
                    }

                    // Handle reconfirmation failure
                    payment.reconfirmationIntent?.let { intent ->
                        if (intent.status == "PENDING") {
                            intent.status = "FAILED"
                            intent.updatedAt = Instant.now()
                            reconfirmationIntentRepository.save(intent)
                        }
                    }
                }
            }
            "payment_method.active" -> {
                savedPaymentMethodService.activateFromWebhook(externalId)
                log.info("Webhook: payment_method {} activated", externalId)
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

    // ── T-Bank event processing (idempotent state machine) ──

    private fun processTBankEvent(event: WebhookEvent) {
        val externalId = event.externalId ?: run {
            log.debug("T-Bank webhook event {} has no externalId, skipping", event.id)
            return
        }

        val payment = paymentRepository.findByExternalId(externalId)
        if (payment == null) {
            log.warn("T-Bank webhook: payment not found for PaymentId {}", externalId)
            return
        }

        // Parse raw status from the stored eventType
        val rawStatus = event.eventType.removePrefix("tbank.").uppercase()

        // Persist raw status for debugging
        payment.providerRawStatus = rawStatus
        // Parse errorCode from payload if available
        runCatching {
            val fields = com.qleex.payments.webhook.parsePayloadFields(event.payload)
            payment.providerLastErrorCode = fields["ErrorCode"]?.toString()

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
            "tbank.confirmed" -> {
                when (currentStatus) {
                    PaymentStatus.CREATING, PaymentStatus.PENDING -> {
                        // One-stage payment: skip AUTHORIZED, go directly to CAPTURED
                        paymentService.markDepositCaptured(externalId)
                        payment.providerRawStatus = rawStatus
                        paymentRepository.save(payment)
                        log.info("T-Bank: payment {} → CAPTURED (one-stage, skip AUTHORIZED)", externalId)
                        handleReconfirmationCompletion(payment)
                    }
                    PaymentStatus.AUTHORIZED -> {
                        // Normal two-stage capture confirmation
                        paymentService.markDepositCaptured(externalId)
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

    private fun handleSaveFromPayment(payment: com.qleex.payments.entity.Payment) {
        try {
            val details = providerPort.getPaymentDetails(payment.externalId!!)
            log.info("Save-from-payment: checking method for payment {}", payment.id)
        } catch (e: Exception) {
            log.error("Failed to save payment method from payment {}: {}", payment.id, e.message)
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
internal fun parsePayloadFields(payload: String): Map<String, Any?> {
    return try {
        @Suppress("UNCHECKED_CAST")
        tools.jackson.databind.json.JsonMapper.builder().build()
            .readValue(payload, Map::class.java) as Map<String, Any?>
    } catch (e: Exception) {
        emptyMap()
    }
}
