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
import com.qleex.payments.repository.RefundRepository
import io.micrometer.core.instrument.MeterRegistry
import org.slf4j.LoggerFactory
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate
import java.time.Clock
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
    private val refundRepository: RefundRepository,
    private val clock: Clock,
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
            val events = webhookEventRepository.findReadyForProcessing(Instant.now(clock))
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
                    event.processedAt = Instant.now(clock)
                    event.error = null
                    meterRegistry.counter("webhook.processed", "source", event.source).increment()
                } catch (e: PermanentWebhookException) {
                    // Security mismatch — will never fix itself; dead-letter immediately
                    event.processedAt = Instant.now(clock)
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
                        event.processedAt = Instant.now(clock)
                        log.error(
                            "Webhook dead-letter after {} attempts: event={}, externalId={}, error={}",
                            event.attempts, event.id, event.externalId, e.message
                        )
                        meterRegistry.counter("webhook.dead_letter").increment()
                    } else {
                        // Exponential backoff: 1, 2, 4, 8, 16 minutes
                        val delayMinutes = (1L shl (event.attempts - 1))
                        event.nextRetryAt = Instant.now(clock).plus(delayMinutes, ChronoUnit.MINUTES)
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

    /**
     * F2 fallback: locate a payment by `OrderId` (= idempotencyKey, UUID) when
     * the webhook arrives before [com.qleex.payments.PaymentCreationService.initiateDeposit]
     * commits the `externalId`. The persisted T-Bank payload contains `OrderId`
     * as a top-level field; parsing the same JSON the controller already
     * normalised keeps this routine self-contained.
     *
     * If the order lookup also misses, returns null and the caller logs the
     * miss — the retry scheduler will pick the event up again on its next tick
     * once Phase 3 has committed.
     */
    private fun tryRecoverByOrderId(event: WebhookEvent): com.qleex.payments.entity.Payment? {
        val orderId = runCatching {
            val fields = com.qleex.payments.webhook.parsePayloadFields(event.payload)
            fields["OrderId"]?.toString()
        }.getOrNull()
        if (orderId.isNullOrBlank()) return null
        val uuid = runCatching { java.util.UUID.fromString(orderId) }.getOrNull() ?: return null
        val recovered = paymentRepository.findByIdempotencyKey(uuid) ?: return null
        meterRegistry.counter("payments.webhook.recovered_by_order_id", "provider", "TBANK").increment()
        log.info("T-Bank webhook: recovered payment {} via OrderId fallback", recovered.id)
        return recovered
    }

    private fun processTBankEventInTransaction(event: WebhookEvent, externalId: String) {
        // F2: T-Bank can fire AUTHORIZED/CONFIRMED milliseconds after Init returns,
        // before Phase 3 of PaymentCreationService.initiateDeposit commits the
        // externalId. In that window findByExternalIdForUpdate returns null even
        // though the payment exists keyed by idempotencyKey (= OrderId). Fall
        // back to OrderId lookup so the webhook is not silently discarded — the
        // existing retry scheduler eventually catches stragglers, but the
        // explicit fallback narrows the window where status transitions land.
        val payment = paymentRepository.findByExternalIdForUpdate(externalId)
            ?: tryRecoverByOrderId(event)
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
                            ?: Instant.now(clock).plus(tBankProperties.holdDurationDays.toLong(), ChronoUnit.DAYS)
                        payment.updatedAt = Instant.now(clock)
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
                    payment.updatedAt = Instant.now(clock)
                    paymentRepository.save(payment)
                    log.info("T-Bank: payment {} → CANCELED (raw={})", externalId, rawStatus)

                    // Handle reconfirmation failure
                    payment.reconfirmationIntent?.let { intent ->
                        if (intent.status == "PENDING") {
                            intent.status = "FAILED"
                            intent.updatedAt = Instant.now(clock)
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
                    // F60: provider-initiated refund (e.g. T-Bank ops, dispute) can fire
                    // tbank.refunded without our `PaymentRefundService` having created a
                    // Refund ledger row. Without a ledger entry, the over-refund guard in
                    // refundPayment() (sumSucceededAmountKopecksByPaymentId) reports 0 and
                    // a future refundPayment call will silently double-refund. Backfill a
                    // reconciliation Refund row before transitioning the payment status.
                    val existingRefunds = refundRepository.findByPaymentId(payment.id!!)
                    val hasLedgerEntry = existingRefunds.any {
                        it.status == com.qleex.payments.enums.RefundStatus.SUCCEEDED ||
                            it.status == com.qleex.payments.enums.RefundStatus.PENDING
                    }
                    if (!hasLedgerEntry) {
                        meterRegistry.counter("payments.webhook.refund_ledger_backfilled", "provider", "TBANK").increment()
                        log.warn(
                            "T-Bank: tbank.refunded webhook for payment {} has no Refund ledger row; " +
                                "creating reconciliation entry to keep over-refund guard accurate",
                            externalId,
                        )
                        val now = Instant.now(clock)
                        val reconciliation = com.qleex.payments.entity.Refund(
                            payment = payment,
                            amountKopecks = payment.amountKopecks,
                            providerRefundId = null,
                            idempotencyKey = java.util.UUID.randomUUID(),
                            status = com.qleex.payments.enums.RefundStatus.SUCCEEDED,
                            requestedAmountKopecks = payment.amountKopecks,
                            providerOperationKey = "webhook_reconciliation_${payment.id}",
                            providerObservedStatus = "REFUNDED",
                            resolvedAt = now,
                            createdAt = now,
                            updatedAt = now,
                        )
                        refundRepository.save(reconciliation)
                    }
                    payment.status = PaymentStatus.REFUNDED
                    payment.updatedAt = Instant.now(clock)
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
        intent.completedAt = Instant.now(clock)
        intent.updatedAt = Instant.now(clock)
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
