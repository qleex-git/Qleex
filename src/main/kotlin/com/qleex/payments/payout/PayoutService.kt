package com.qleex.payments.payout

import com.qleex.audit.AuditService
import com.qleex.bookings.enums.BookingStatus
import com.qleex.common.exception.BusinessRuleException
import com.qleex.common.exception.NotFoundException
import com.qleex.masters.repository.MasterProfileRepository
import com.qleex.notifications.transport.LifecycleEmailService
import com.qleex.payments.entity.MasterPayoutSettings
import com.qleex.payments.enums.PayoutMethod
import com.qleex.payments.payout.dto.PayoutDto
import com.qleex.payments.payout.dto.PayoutSettingsDto
import com.qleex.payments.payout.dto.PayoutSummaryDto
import com.qleex.payments.payout.dto.UpdatePayoutSettingsDto
import com.qleex.payments.payout.entity.Payout
import com.qleex.payments.payout.enums.PayoutFlowType
import com.qleex.payments.payout.enums.PayoutStatus
import com.qleex.payments.payout.enums.VerificationStatus
import com.qleex.payments.payout.repository.MasterPayoutSettingsRepository
import com.qleex.payments.payout.repository.PayoutRepository
import com.qleex.payments.repository.PaymentRepository
import com.qleex.users.enums.AuthProvider
import com.qleex.users.repository.UserAuthIdentityRepository
import com.qleex.users.repository.UserRepository
import io.micrometer.core.instrument.MeterRegistry
import org.slf4j.LoggerFactory
import org.springframework.data.domain.Page
import org.springframework.data.domain.PageRequest
import org.springframework.data.domain.Pageable
import org.springframework.data.domain.Sort
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.UUID

@Service
class PayoutService(
    private val payoutRepository: PayoutRepository,
    private val paymentRepository: PaymentRepository,
    private val settingsRepository: MasterPayoutSettingsRepository,
    private val providerPort: PayoutProviderPort,
    private val encryptionService: PayoutEncryptionService,
    private val auditService: AuditService,
    private val properties: PayoutProperties,
    private val meterRegistry: MeterRegistry,
    private val masterRepository: MasterProfileRepository,
    private val userRepository: UserRepository,
    private val identityRepository: UserAuthIdentityRepository,
    private val lifecycleEmailService: LifecycleEmailService,
    private val clock: Clock,
    private val payoutBatchNotifier: PayoutBatchNotifier,
    private val appUrlProperties: com.qleex.common.config.AppUrlProperties,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    // ─── Payout processing ──────────────────────────────────────────────

    @Transactional
    fun processEligiblePayouts(batchSize: Int = 50) {
        val now = Instant.now(clock)
        val pageable = PageRequest.of(0, batchSize)

        // Find PENDING payouts whose available_at has passed
        val eligible = payoutRepository.findEligible(PayoutStatus.PENDING, now, pageable)
        if (eligible.isEmpty()) return

        log.info("Processing {} eligible payouts", eligible.size)

        // Track terminal outcomes so the post-batch admin notification can
        // accurately report success/failure split. `submitPayout` flips status
        // to SUCCEEDED or PENDING (provider-acked); explicit FAILED happens
        // only in the catch branch below. Status read AFTER submit so we see
        // the terminal value.
        var succeeded = 0
        var failed = 0
        var totalAmountKopecks = 0L
        eligible.forEach { payout ->
            try {
                submitPayout(payout)
                if (payout.status == PayoutStatus.SUCCEEDED) succeeded++
                totalAmountKopecks += payout.netAmountKopecks
            } catch (e: Exception) {
                log.error("Failed to submit payout {}: {}", payout.id, e.message)
                payout.status = PayoutStatus.FAILED
                payout.errorMessage = e.message?.take(500)
                payout.updatedAt = Instant.now(clock)
                payoutRepository.save(payout)
                meterRegistry.counter("payouts.submit_error").increment()
                failed++
            }
        }

        // Best-effort batch summary email — wires payout-batch-complete-admin.
        // runCatching to keep a notifier failure from rolling back the batch
        // (the actual state is durable in the database regardless).
        runCatching {
            payoutBatchNotifier.notifyComplete(
                processed = eligible.size,
                succeeded = succeeded,
                failed = failed,
                totalAmountKopecks = totalAmountKopecks,
            )
        }.onFailure { log.warn("payout-batch-complete notification failed: {}", it.message) }
    }

    @Transactional
    fun createPendingPayouts() {
        val now = Instant.now(clock)
        val holdDuration = Duration.ofHours(properties.holdHours)

        // Find CAPTURED DEPOSIT payments that don't yet have a payout
        // B10 — pageable bound. Payout service outage → backlog of CAPTURED
        // deposits awaiting payout. 500/tick stops one bad tick from being
        // worse than no tick. Next iteration picks the remainder.
        val capturedPayments = paymentRepository.findCapturedDepositsWithoutPayout(
            now.minus(holdDuration),
            org.springframework.data.domain.PageRequest.of(0, 500),
        )

        capturedPayments.forEach { payment ->
            val booking = payment.booking
            if (booking.status != BookingStatus.COMPLETED) return@forEach

            val capturedAt = payment.capturedAt ?: return@forEach
            val availableAt = capturedAt.plus(holdDuration)
            if (availableAt.isAfter(now)) return@forEach

            // Check payout doesn't already exist (UNIQUE constraint also guards)
            if (payoutRepository.findByPaymentId(payment.id!!) != null) return@forEach

            val master = booking.master
            val settings = settingsRepository.findByMasterId(master.id!!) ?: return@forEach
            if (settings.verificationStatus != VerificationStatus.VERIFIED) return@forEach

            val payout = Payout(
                payment = payment,
                master = master,
                masterUser = master.user,
                grossAmountKopecks = payment.capturedAmountKopecks ?: payment.amountKopecks,
                platformFeeKopecks = payment.platformFeeKopecks,
                netAmountKopecks = payment.masterPayoutKopecks,
                status = PayoutStatus.PENDING,
                availableAt = availableAt,
                provider = properties.provider.uppercase(),
                providerFlowType = if (settings.isSelfEmployed) PayoutFlowType.SELF_EMPLOYED_REGISTRY else PayoutFlowType.BANK_TRANSFER,
                providerOperationKey = "payout_${payment.id}",
            )

            // F10: the existence check above is racy across two concurrent scheduler
            // ticks (e.g. distributed-lock momentary lapse during a Redis hiccup).
            // Two pods can both see "no payout yet" and both reach `save`. The
            // `payouts.payment_id` UNIQUE constraint catches the dupe at the DB,
            // but without a catch the `DataIntegrityViolationException` propagates
            // through CONTINUE_PER_ITEM and surfaces as a noisy ERROR every time.
            // Catch it explicitly — the constraint did its job; treat as info.
            try {
                payoutRepository.save(payout)
            } catch (e: org.springframework.dao.DataIntegrityViolationException) {
                meterRegistry.counter("payouts.duplicate_skipped").increment()
                log.info("Payout already exists for payment {} (race-skipped): {}", payment.id, e.message?.take(120))
                return@forEach
            }
            auditService.log(
                action = "PAYOUT_CREATED",
                actorId = null,
                entityType = "PAYOUT",
                entityId = payout.id.toString(),
                metadata = """{"paymentId":"${payment.id}","masterId":"${master.id}","netKopecks":${payout.netAmountKopecks}}""",
            )
            meterRegistry.counter("payouts.created").increment()
            log.info("Created PENDING payout {} for payment {} (net={})", payout.id, payment.id, payout.netAmountKopecks)
        }
    }

    private fun submitPayout(payout: Payout) {
        val settings = settingsRepository.findByMasterId(payout.master.id!!)
            ?: throw BusinessRuleException("Настройки выплат не найдены для мастера ${payout.master.id}")

        val request = SubmitPayoutRequest(
            operationKey = payout.providerOperationKey ?: "payout_${payout.payment.id}",
            amountKopecks = payout.netAmountKopecks,
            recipientCard = settings.cardNumberEncrypted?.let { encryptionService.decrypt(it) },
            recipientAccount = settings.bankAccountEncrypted?.let { encryptionService.decrypt(it) },
            recipientBik = settings.bik,
            recipientPhone = settings.phone,
            recipientInn = settings.inn,
            flowType = payout.providerFlowType,
            description = "Выплата Qleex #${payout.id}",
        )

        val response = providerPort.submitPayout(request)

        payout.providerPayoutId = response.providerPayoutId
        payout.providerBatchId = response.batchId
        payout.providerCorrelationId = response.correlationId
        payout.scheduledAt = Instant.now(clock)
        payout.updatedAt = Instant.now(clock)

        when (response.status) {
            ProviderPayoutStatus.SUCCEEDED -> {
                payout.status = PayoutStatus.SUCCEEDED
                payout.processedAt = Instant.now(clock)
                meterRegistry.counter("payouts.succeeded").increment()
                auditService.log(
                    action = "PAYOUT_SUCCEEDED",
                    entityType = "PAYOUT",
                    entityId = payout.id.toString(),
                )
            }
            ProviderPayoutStatus.PROCESSING, ProviderPayoutStatus.PENDING -> {
                payout.status = PayoutStatus.PROCESSING
                meterRegistry.counter("payouts.submitted").increment()
                auditService.log(
                    action = "PAYOUT_SUBMITTED",
                    entityType = "PAYOUT",
                    entityId = payout.id.toString(),
                )
            }
            ProviderPayoutStatus.FAILED -> {
                payout.status = PayoutStatus.FAILED
                payout.errorMessage = "Провайдер вернул ошибку при отправке"
                meterRegistry.counter("payouts.failed").increment()
                auditService.log(
                    action = "PAYOUT_FAILED",
                    entityType = "PAYOUT",
                    entityId = payout.id.toString(),
                    metadata = """{"error":"Провайдер вернул ошибку при отправке"}""",
                )
            }
        }

        payoutRepository.save(payout)
    }

    // ─── Reconciliation ─────────────────────────────────────────────────

    @Transactional
    fun reconcileProcessingPayouts() {
        val processing = payoutRepository.findProcessing()
        if (processing.isEmpty()) return

        log.info("Reconciling {} PROCESSING payouts", processing.size)

        processing.forEach { payout ->
            val providerPayoutId = payout.providerPayoutId ?: return@forEach
            try {
                val statusResponse = providerPort.getOperationStatus(providerPayoutId)

                when (statusResponse.status) {
                    ProviderPayoutStatus.SUCCEEDED -> {
                        payout.status = PayoutStatus.SUCCEEDED
                        payout.processedAt = Instant.now(clock)
                        payout.updatedAt = Instant.now(clock)
                        payoutRepository.save(payout)
                        meterRegistry.counter("payouts.reconcile_succeeded").increment()
                        auditService.log(
                            action = "PAYOUT_SUCCEEDED",
                            entityType = "PAYOUT",
                            entityId = payout.id.toString(),
                        )
                        log.info("Payout {} reconciled → SUCCEEDED", payout.id)
                    }
                    ProviderPayoutStatus.FAILED -> {
                        payout.status = PayoutStatus.FAILED
                        payout.errorMessage = statusResponse.errorMessage?.take(500)
                        payout.updatedAt = Instant.now(clock)
                        payoutRepository.save(payout)
                        meterRegistry.counter("payouts.reconcile_failed").increment()
                        auditService.log(
                            action = "PAYOUT_FAILED",
                            entityType = "PAYOUT",
                            entityId = payout.id.toString(),
                            metadata = """{"error":"${statusResponse.errorMessage?.take(200)}"}""",
                        )
                        log.warn("Payout {} reconciled → FAILED: {}", payout.id, statusResponse.errorMessage)
                    }
                    else -> {
                        log.debug("Payout {} still PROCESSING", payout.id)
                    }
                }
            } catch (e: Exception) {
                log.error("Failed to reconcile payout {}: {}", payout.id, e.message)
            }
        }
    }

    // ─── Admin: retry ───────────────────────────────────────────────────

    @Transactional
    fun retryFailedPayout(payoutId: UUID, adminId: UUID): Payout {
        val old = payoutRepository.findById(payoutId).orElseThrow { NotFoundException("Выплата не найдена") }

        if (old.status != PayoutStatus.FAILED) {
            throw BusinessRuleException("Можно повторить только неудачные выплаты (текущий статус: ${old.status})")
        }

        // If provider already succeeded, don't retry
        if (old.providerPayoutId != null) {
            val providerStatus = providerPort.getOperationStatus(old.providerPayoutId!!)
            if (providerStatus.status == ProviderPayoutStatus.SUCCEEDED) {
                old.status = PayoutStatus.SUCCEEDED
                old.processedAt = Instant.now(clock)
                old.updatedAt = Instant.now(clock)
                payoutRepository.save(old)
                throw BusinessRuleException("Провайдер уже успешно выполнил эту выплату — статус скорректирован")
            }
        }

        val retry = Payout(
            payment = old.payment,
            master = old.master,
            masterUser = old.masterUser,
            grossAmountKopecks = old.grossAmountKopecks,
            platformFeeKopecks = old.platformFeeKopecks,
            netAmountKopecks = old.netAmountKopecks,
            status = PayoutStatus.PENDING,
            availableAt = Instant.now(clock),
            provider = old.provider,
            providerFlowType = old.providerFlowType,
            providerOperationKey = "payout_${old.payment.id}_retry${old.attemptNo + 1}",
            attemptNo = old.attemptNo + 1,
        )

        // Remove UNIQUE constraint conflict: old payout keeps its payment_id
        // New retry payout references the same payment — need to cancel old first
        old.status = PayoutStatus.CANCELLED
        old.updatedAt = Instant.now(clock)
        payoutRepository.save(old)

        val saved = payoutRepository.save(retry)

        auditService.log(
            action = "PAYOUT_RETRY",
            actorId = adminId,
            entityType = "PAYOUT",
            entityId = saved.id.toString(),
            metadata = """{"originalPayoutId":"$payoutId","attemptNo":${retry.attemptNo}}""",
        )
        meterRegistry.counter("payouts.retry").increment()
        log.info("Admin {} retried payout {} → new payout {} (attempt #{})", adminId, payoutId, saved.id, retry.attemptNo)

        return saved
    }

    // ─── Admin: verify/reject settings ──────────────────────────────────

    @Transactional
    fun verifySettings(masterId: UUID, adminId: UUID) {
        val settings = settingsRepository.findByMasterId(masterId)
            ?: throw NotFoundException("Настройки выплат не найдены")
        settings.verificationStatus = VerificationStatus.VERIFIED
        settings.verifiedAt = Instant.now(clock)
        settings.verificationError = null
        settings.updatedAt = Instant.now(clock)
        settingsRepository.save(settings)

        auditService.log(
            action = "PAYOUT_SETTINGS_VERIFIED",
            actorId = adminId,
            entityType = "PAYOUT_SETTINGS",
            entityId = settings.id.toString(),
            metadata = """{"masterId":"$masterId"}""",
        )

        // Phase C+ part 4 — notify the master.
        notifyPayoutSettingsStatus(masterId, verifiedAt = settings.verifiedAt, rejectReason = null)
    }

    @Transactional
    fun rejectSettings(masterId: UUID, adminId: UUID, reason: String?) {
        val settings = settingsRepository.findByMasterId(masterId)
            ?: throw NotFoundException("Настройки выплат не найдены")
        settings.verificationStatus = VerificationStatus.REJECTED
        settings.verificationError = reason
        settings.updatedAt = Instant.now(clock)
        settingsRepository.save(settings)

        auditService.log(
            action = "PAYOUT_SETTINGS_REJECTED",
            actorId = adminId,
            entityType = "PAYOUT_SETTINGS",
            entityId = settings.id.toString(),
            metadata = """{"masterId":"$masterId","reason":"${reason?.take(200)}"}""",
        )

        // Phase C+ part 4 — notify the master with the reason.
        notifyPayoutSettingsStatus(masterId, verifiedAt = null, rejectReason = reason)
    }

    /**
     * Phase C+ part 4 helper — resolves master's user + email + locale and
     * dispatches the appropriate verified / rejected notification. Best-
     * effort: any failure here logs + drops; the verify/reject DB state is
     * authoritative regardless of email outcome.
     */
    private fun notifyPayoutSettingsStatus(masterId: UUID, verifiedAt: Instant?, rejectReason: String?) {
        runCatching {
            val master = masterRepository.findById(masterId).orElse(null) ?: return
            val user = master.user
            val email = identityRepository.findAllByUserId(user.id!!)
                .firstOrNull { it.provider == AuthProvider.EMAIL && it.verified }
                ?.providerUserId ?: return
            val locale = java.util.Locale.forLanguageTag(user.preferredLanguage.name.lowercase())
            if (verifiedAt != null) {
                lifecycleEmailService.sendPayoutSettingsVerified(
                    to = email,
                    locale = locale,
                    verifiedAt = verifiedAt,
                    ctaUrl = appUrlProperties.masterUrl("/payouts"),
                )
            } else {
                lifecycleEmailService.sendPayoutSettingsRejected(
                    to = email,
                    locale = locale,
                    rejectedAt = Instant.now(clock),
                    rejectReason = rejectReason,
                    ctaUrl = appUrlProperties.masterUrl("/payouts/settings"),
                )
            }
        }.onFailure { ex ->
            log.warn("notifyPayoutSettingsStatus failed for master={}: {}", masterId, ex.message)
        }
    }

    // ─── Master-facing reads ────────────────────────────────────────────

    @Transactional(readOnly = true)
    fun getPayoutsForMaster(masterId: UUID, page: Int, size: Int): Page<PayoutDto> {
        val pageable = PageRequest.of(page, size, Sort.by(Sort.Direction.DESC, "createdAt"))
        return payoutRepository.findByMasterId(masterId, pageable).map { it.toDto() }
    }

    @Transactional(readOnly = true)
    fun getPayoutSummary(masterId: UUID): PayoutSummaryDto {
        val pendingKopecks = payoutRepository.sumNetAmountByMasterAndStatus(masterId, PayoutStatus.PENDING) +
            payoutRepository.sumNetAmountByMasterAndStatus(masterId, PayoutStatus.PROCESSING)
        val paidKopecks = payoutRepository.sumNetAmountByMasterAndStatus(masterId, PayoutStatus.SUCCEEDED)

        val lastPayout = payoutRepository.findLastSucceeded(masterId, PageRequest.of(0, 1)).firstOrNull()

        // Next eligible: find earliest PENDING payout
        val nextEligible = payoutRepository.findEligible(
            PayoutStatus.PENDING,
            Instant.now(clock).plus(Duration.ofDays(365)),
            PageRequest.of(0, 1, Sort.by("availableAt")),
        ).firstOrNull()

        return PayoutSummaryDto(
            pendingAmountKopecks = pendingKopecks,
            pendingAmount = pendingKopecks / 100,
            paidAmountKopecks = paidKopecks,
            paidAmount = paidKopecks / 100,
            lastPayoutAt = lastPayout?.processedAt,
            nextEligibleAt = nextEligible?.availableAt,
        )
    }

    // ─── Settings CRUD ──────────────────────────────────────────────────

    @Transactional(readOnly = true)
    fun getPayoutSettings(masterId: UUID): PayoutSettingsDto? {
        val settings = settingsRepository.findByMasterId(masterId) ?: return null
        return settings.toDto()
    }

    @Transactional
    fun updatePayoutSettings(masterId: UUID, userId: UUID, dto: UpdatePayoutSettingsDto, masterProfile: com.qleex.masters.entity.MasterProfile): PayoutSettingsDto {
        validateSettingsDto(dto)

        var settings = settingsRepository.findByMasterId(masterId)
        if (settings == null) {
            settings = MasterPayoutSettings(master = masterProfile)
        }

        settings.method = dto.method
        settings.inn = dto.inn
        settings.phone = dto.phone
        settings.bik = dto.bik
        settings.isSelfEmployed = dto.isSelfEmployed
        settings.cardNumberEncrypted = dto.cardNumber?.let { encryptionService.encrypt(it) }
        settings.bankAccountEncrypted = dto.bankAccount?.let { encryptionService.encrypt(it) }

        // Reset verification on any change
        settings.verificationStatus = VerificationStatus.PENDING_REVIEW
        settings.verifiedAt = null
        settings.verificationError = null
        settings.updatedAt = Instant.now(clock)

        settingsRepository.save(settings)

        auditService.log(
            action = "PAYOUT_SETTINGS_UPDATED",
            actorId = userId,
            entityType = "PAYOUT_SETTINGS",
            entityId = settings.id.toString(),
            metadata = """{"method":"${dto.method}","masterId":"$masterId"}""",
        )

        return settings.toDto()
    }

    fun validateSettingsDto(dto: UpdatePayoutSettingsDto): List<String> {
        val errors = mutableListOf<String>()

        when (dto.method) {
            PayoutMethod.CARD -> {
                if (dto.cardNumber.isNullOrBlank()) errors.add("Номер карты обязателен для метода CARD")
            }
            PayoutMethod.BANK_ACCOUNT -> {
                if (dto.bankAccount.isNullOrBlank()) errors.add("Расчётный счёт обязателен для метода BANK_ACCOUNT")
                if (dto.bik.isNullOrBlank()) errors.add("БИК обязателен для метода BANK_ACCOUNT")
            }
            PayoutMethod.SBP -> {
                if (dto.phone.isNullOrBlank()) errors.add("Телефон обязателен для метода СБП")
            }
        }

        if (dto.isSelfEmployed && dto.inn.isNullOrBlank()) {
            errors.add("ИНН обязателен для самозанятых")
        }

        if (errors.isNotEmpty()) {
            throw BusinessRuleException(errors.joinToString("; "))
        }

        return errors
    }

    // ─── Admin reads ────────────────────────────────────────────────────

    @Transactional(readOnly = true)
    fun getPayoutsFiltered(
        status: PayoutStatus?,
        masterId: UUID?,
        from: Instant?,
        to: Instant?,
        pageable: Pageable,
    ): Page<PayoutDto> = payoutRepository.findFiltered(status, masterId, from, to, pageable).map { it.toDto() }

    @Transactional(readOnly = true)
    fun getPayoutById(payoutId: UUID): PayoutDto {
        val payout = payoutRepository.findById(payoutId).orElseThrow { NotFoundException("Выплата не найдена") }
        return payout.toDto()
    }

    @Transactional(readOnly = true)
    fun getPayoutStats(): PayoutStatsDto {
        val succeeded = payoutRepository.countByStatus(PayoutStatus.SUCCEEDED)
        val failed = payoutRepository.countByStatus(PayoutStatus.FAILED)
        val processing = payoutRepository.countByStatus(PayoutStatus.PROCESSING)
        val pending = payoutRepository.countByStatus(PayoutStatus.PENDING)
        val totalPaidKopecks = payoutRepository.sumTotalPaidOut()

        return PayoutStatsDto(
            succeededCount = succeeded,
            failedCount = failed,
            processingCount = processing,
            pendingCount = pending,
            totalPaidKopecks = totalPaidKopecks,
            totalPaid = totalPaidKopecks / 100,
            successRate = if (succeeded + failed > 0) succeeded.toDouble() / (succeeded + failed) else 0.0,
        )
    }

    // ─── Support reads ──────────────────────────────────────────────────

    @Transactional(readOnly = true)
    fun getPayoutsForSupport(masterId: UUID?, bookingId: UUID?, pageable: Pageable): Page<PayoutDto> = payoutRepository.findForSupport(masterId, bookingId, pageable).map {
        it.toDto()
    }

    // ─── Mapping ────────────────────────────────────────────────────────

    private fun Payout.toDto() = PayoutDto(
        id = id!!,
        paymentId = payment.id!!,
        grossAmountKopecks = grossAmountKopecks,
        grossAmount = grossAmountKopecks / 100,
        platformFeeKopecks = platformFeeKopecks,
        platformFee = platformFeeKopecks / 100,
        netAmountKopecks = netAmountKopecks,
        netAmount = netAmountKopecks / 100,
        status = status,
        flowType = providerFlowType,
        availableAt = availableAt,
        scheduledAt = scheduledAt,
        processedAt = processedAt,
        attemptNo = attemptNo,
        errorMessage = errorMessage,
        createdAt = createdAt,
    )

    private fun MasterPayoutSettings.toDto() = PayoutSettingsDto(
        method = method,
        maskedCard = cardNumberEncrypted?.let { maskCard(encryptionService.decrypt(it)) },
        maskedAccount = bankAccountEncrypted?.let { maskAccount(encryptionService.decrypt(it)) },
        maskedPhone = phone?.let { maskPhone(it) },
        maskedInn = inn?.let { maskInn(it) },
        bik = bik,
        isSelfEmployed = isSelfEmployed,
        verificationStatus = verificationStatus,
        verifiedAt = verifiedAt,
        verificationError = verificationError,
    )

    companion object {
        fun maskCard(card: String): String {
            if (card.length < 4) return "****"
            return "**** **** **** ${card.takeLast(4)}"
        }

        fun maskAccount(account: String): String {
            if (account.length < 4) return "****"
            return "****...${account.takeLast(4)}"
        }

        fun maskPhone(phone: String): String {
            if (phone.length < 4) return "+7***"
            return "${phone.take(2)}***...${phone.takeLast(2)}"
        }

        fun maskInn(inn: String): String {
            if (inn.length < 4) return "****"
            return "${inn.take(2)}${"*".repeat(inn.length - 4)}${inn.takeLast(2)}"
        }
    }
}

data class PayoutStatsDto(
    val succeededCount: Long,
    val failedCount: Long,
    val processingCount: Long,
    val pendingCount: Long,
    val totalPaidKopecks: Long,
    val totalPaid: Long,
    val successRate: Double,
)
