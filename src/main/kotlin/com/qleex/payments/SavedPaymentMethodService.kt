package com.qleex.payments

import com.qleex.audit.AuditService
import com.qleex.common.config.AppUrlProperties
import com.qleex.common.exception.NotFoundException
import com.qleex.payments.dto.BindCardResponseDto
import com.qleex.payments.dto.BindingStatusDto
import com.qleex.payments.dto.SavedPaymentMethodDto
import com.qleex.payments.entity.CardBindingIntent
import com.qleex.payments.entity.SavedPaymentMethod
import com.qleex.payments.enums.BindingSource
import com.qleex.payments.enums.ConsentSource
import com.qleex.payments.enums.PaymentMethodDeactivationReason
import com.qleex.payments.enums.PaymentMethodType
import com.qleex.payments.enums.PaymentProvider
import com.qleex.payments.enums.SavedPaymentMethodStatus
import com.qleex.payments.enums.UsageType
import com.qleex.payments.provider.BindCardRequest
import com.qleex.payments.provider.PaymentProviderPort
import com.qleex.payments.provider.ProviderPaymentMethodDetails
import com.qleex.payments.repository.CardBindingIntentRepository
import com.qleex.payments.repository.SavedPaymentMethodRepository
import com.qleex.users.entity.User
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import tools.jackson.databind.json.JsonMapper
import java.time.Clock
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID

data class ConsentSnapshot(
    val givenAt: Instant,
    val source: ConsentSource,
    val ip: String?,
    val userAgent: String?,
)

@Service
class SavedPaymentMethodService(
    private val savedPaymentMethodRepository: SavedPaymentMethodRepository,
    private val cardBindingIntentRepository: CardBindingIntentRepository,
    private val providerPort: PaymentProviderPort,
    private val appUrlProperties: AppUrlProperties,
    private val deviceTrustProperties: DeviceTrustProperties,
    private val auditService: AuditService,
    private val paymentFlowProperties: PaymentFlowProperties,
    private val clock: Clock,
) {
    private val log = LoggerFactory.getLogger(javaClass)
    private val objectMapper = JsonMapper.builder().build()

    companion object {
        private const val CARD_BIND_RETURN_PATH = "/profile/cards/bind-return"

        private val DEFINITIVE_REASONS = mapOf(
            "permission_revoked" to PaymentMethodDeactivationReason.PROVIDER_PERMISSION_REVOKED,
            "payment_method_restricted" to PaymentMethodDeactivationReason.PROVIDER_METHOD_RESTRICTED,
            "fraud_suspected" to PaymentMethodDeactivationReason.PROVIDER_FRAUD_SUSPECTED,
            "country_forbidden" to PaymentMethodDeactivationReason.PROVIDER_COUNTRY_FORBIDDEN,
            "card_expired" to PaymentMethodDeactivationReason.CARD_EXPIRED,
        )

        private val SOFT_DECLINE_REASONS = setOf(
            "insufficient_funds", "issuer_unavailable", "3d_secure_failed",
            "payment_method_limit_exceeded", "expired_on_confirmation", "internal_timeout",
        )
    }

    fun listForUser(userId: UUID): List<SavedPaymentMethodDto> =
        savedPaymentMethodRepository.findByUserId(userId)
            .filter { it.status == SavedPaymentMethodStatus.ACTIVE }
            .map { SavedPaymentMethodDto.from(it) }

    fun listEligibleForCheckout(userId: UUID): List<SavedPaymentMethodDto> =
        savedPaymentMethodRepository.findActiveByUserId(userId)
            .filter { it.paymentMethodType == PaymentMethodType.BANK_CARD }
            .map { SavedPaymentMethodDto.from(it) }

    fun getActiveForUser(userId: UUID, methodId: UUID): SavedPaymentMethod =
        savedPaymentMethodRepository.findActiveByUserIdAndId(userId, methodId)
            ?: throw NotFoundException("Сохранённый способ оплаты не найден")

    @Transactional
    fun setDefault(userId: UUID, methodId: UUID) {
        val method = getActiveForUser(userId, methodId)

        // Remove existing default
        savedPaymentMethodRepository.findDefaultByUserIdAndStatus(userId, SavedPaymentMethodStatus.ACTIVE)?.let {
            if (it.id != methodId) {
                it.isDefault = false
                it.updatedAt = Instant.now(clock)
                savedPaymentMethodRepository.save(it)
            }
        }

        method.isDefault = true
        method.updatedAt = Instant.now(clock)
        savedPaymentMethodRepository.save(method)

        auditService.log(
            action = "CARD_SET_DEFAULT",
            actorId = userId,
            entityType = "SAVED_PAYMENT_METHOD",
            entityId = methodId.toString(),
            metadata = objectMapper.writeValueAsString(mapOf("cardType" to method.cardType, "last4" to method.cardLast4)),
        )
    }

    @Transactional
    fun deactivate(userId: UUID, methodId: UUID, reason: PaymentMethodDeactivationReason = PaymentMethodDeactivationReason.USER_REQUEST) {
        val method = savedPaymentMethodRepository.findByUserIdAndId(userId, methodId)
            ?: throw NotFoundException("Сохранённый способ оплаты не найден")

        if (method.status != SavedPaymentMethodStatus.ACTIVE) return // idempotent

        method.status = SavedPaymentMethodStatus.DEACTIVATED
        method.deactivationReason = reason
        method.isDefault = false
        method.deactivatedAt = Instant.now(clock)
        method.updatedAt = Instant.now(clock)
        savedPaymentMethodRepository.save(method)

        auditService.log(
            action = "CARD_DEACTIVATED",
            actorId = userId,
            entityType = "SAVED_PAYMENT_METHOD",
            entityId = methodId.toString(),
            metadata = objectMapper.writeValueAsString(mapOf("reason" to reason, "cardType" to method.cardType, "last4" to method.cardLast4)),
        )
    }

    @Transactional
    fun initiateBinding(user: User, deviceId: String?, ip: String?, ua: String?): BindCardResponseDto {
        val provider = resolveProvider()
        val idempotencyKey = UUID.randomUUID()

        val intent = cardBindingIntentRepository.save(
            CardBindingIntent(
                user = user,
                deviceId = deviceId,
                provider = provider,
                providerIdempotenceKey = idempotencyKey,
                consentGivenAt = Instant.now(clock),
                consentIp = ip,
                consentUserAgent = ua,
                expiresAt = Instant.now(clock).plus(deviceTrustProperties.bindingExpirationMinutes, ChronoUnit.MINUTES),
            )
        )

        val returnUrl = appUrlProperties.clientUrl(CARD_BIND_RETURN_PATH) + "?intentId=${intent.id}"

        val resp = providerPort.bindCard(
            BindCardRequest(
                idempotencyKey = idempotencyKey,
                returnUrl = returnUrl,
                merchantCustomerId = user.id.toString(),
            )
        )

        intent.externalPaymentId = resp.externalPaymentId
        intent.updatedAt = Instant.now(clock)
        cardBindingIntentRepository.save(intent)

        auditService.log(
            action = "CARD_BINDING_INITIATED",
            actorId = user.id,
            entityType = "CARD_BINDING_INTENT",
            entityId = intent.id.toString(),
        )

        return BindCardResponseDto(
            intentId = intent.id!!,
            confirmationUrl = resp.confirmationUrl,
        )
    }

    @Transactional
    fun activateFromWebhook(externalPaymentId: String) {
        val intent = cardBindingIntentRepository.findPendingByExternalPaymentId(externalPaymentId)
        if (intent == null) {
            log.info("No pending binding intent for externalPaymentId={}, ignoring", externalPaymentId)
            return
        }
        if (intent.status != "PENDING") return

        val details = try {
            providerPort.getPaymentMethodDetails(externalPaymentId)
        } catch (e: Exception) {
            log.error("Failed to get payment method details for {}: {}", externalPaymentId, e.message)
            return
        }

        if (!details.active) {
            log.warn("Payment method {} is not active, skipping activation", externalPaymentId)
            return
        }

        val savedMethod = createOrUpdateSavedMethod(
            user = intent.user,
            providerPaymentMethodId = externalPaymentId,
            details = details,
            bindingSource = BindingSource.ZERO_AMOUNT_BIND,
            consent = ConsentSnapshot(
                givenAt = intent.consentGivenAt,
                source = ConsentSource.PROFILE_BIND,
                ip = intent.consentIp,
                userAgent = intent.consentUserAgent,
            ),
            deviceId = intent.deviceId,
        )

        intent.status = "COMPLETED"
        intent.completedAt = Instant.now(clock)
        intent.updatedAt = Instant.now(clock)
        cardBindingIntentRepository.save(intent)

        auditService.log(
            action = "CARD_ACTIVATED",
            actorId = intent.user.id,
            entityType = "SAVED_PAYMENT_METHOD",
            entityId = savedMethod.id.toString(),
            metadata = objectMapper.writeValueAsString(mapOf("cardType" to details.cardType, "last4" to details.cardLast4, "source" to "ZERO_AMOUNT_BIND")),
        )
    }

    @Transactional
    fun saveFromPaymentResponse(
        userId: UUID,
        user: User,
        providerPaymentMethodId: String,
        details: ProviderPaymentMethodDetails,
        consent: ConsentSnapshot,
    ): SavedPaymentMethod {
        val method = createOrUpdateSavedMethod(
            user = user,
            providerPaymentMethodId = providerPaymentMethodId,
            details = details,
            bindingSource = BindingSource.PAYMENT,
            consent = consent,
            deviceId = null,
        )

        auditService.log(
            action = "CARD_SAVED_FROM_PAYMENT",
            actorId = userId,
            entityType = "SAVED_PAYMENT_METHOD",
            entityId = method.id.toString(),
            metadata = objectMapper.writeValueAsString(mapOf("cardType" to details.cardType, "last4" to details.cardLast4, "source" to "PAYMENT")),
        )

        return method
    }

    @Transactional
    fun deactivateByProvider(providerPaymentMethodId: String, reason: PaymentMethodDeactivationReason) {
        val method = savedPaymentMethodRepository.findByProviderPaymentMethodId(providerPaymentMethodId)
        if (method == null || method.status != SavedPaymentMethodStatus.ACTIVE) return

        method.status = SavedPaymentMethodStatus.REVOKED
        method.deactivationReason = reason
        method.isDefault = false
        method.deactivatedAt = Instant.now(clock)
        method.updatedAt = Instant.now(clock)
        savedPaymentMethodRepository.save(method)

        auditService.log(
            action = "CARD_AUTO_DEACTIVATED",
            actorId = method.user.id,
            entityType = "SAVED_PAYMENT_METHOD",
            entityId = method.id.toString(),
            metadata = objectMapper.writeValueAsString(mapOf("reason" to reason, "cardType" to method.cardType, "last4" to method.cardLast4)),
        )
    }

    fun classifyProviderFailure(cancellationReason: String?): FailureClassification {
        if (cancellationReason == null) return FailureClassification.INVESTIGATE

        DEFINITIVE_REASONS[cancellationReason]?.let {
            return FailureClassification.Definitive(it)
        }

        if (cancellationReason in SOFT_DECLINE_REASONS) {
            return FailureClassification.SoftDecline
        }

        return FailureClassification.INVESTIGATE
    }

    @Transactional
    fun handlePaymentFailure(methodId: UUID, cancellationReason: String?) {
        val method = savedPaymentMethodRepository.findById(methodId).orElse(null) ?: return
        if (method.status != SavedPaymentMethodStatus.ACTIVE) return

        method.lastAutopayFailureReason = cancellationReason
        method.updatedAt = Instant.now(clock)

        when (val classification = classifyProviderFailure(cancellationReason)) {
            is FailureClassification.Definitive -> {
                deactivateByProvider(method.providerPaymentMethodId, classification.reason)
            }
            FailureClassification.SoftDecline -> {
                savedPaymentMethodRepository.save(method)
            }
            FailureClassification.INVESTIGATE -> {
                log.warn("Unclassified autopay failure for method {}: {}", methodId, cancellationReason)
                savedPaymentMethodRepository.save(method)
            }
        }
    }

    @Transactional
    fun deactivateAllForAccountDeletion(userId: UUID) {
        savedPaymentMethodRepository.findActiveByUserId(userId).forEach { method ->
            method.status = SavedPaymentMethodStatus.DEACTIVATED
            method.deactivationReason = PaymentMethodDeactivationReason.ACCOUNT_DELETION
            method.isDefault = false
            method.deactivatedAt = Instant.now(clock)
            method.updatedAt = Instant.now(clock)
            savedPaymentMethodRepository.save(method)
        }
    }

    fun getBindingStatus(userId: UUID, intentId: UUID): BindingStatusDto {
        val intent = cardBindingIntentRepository.findByUserIdAndId(userId, intentId)
            ?: throw NotFoundException("Намерение привязки не найдено")

        val savedMethodId = if (intent.status == "COMPLETED" && intent.externalPaymentId != null) {
            savedPaymentMethodRepository.findByProviderPaymentMethodId(intent.externalPaymentId!!)?.id
        } else {
            null
        }

        return BindingStatusDto(
            intentId = intent.id!!,
            status = intent.status,
            savedPaymentMethodId = savedMethodId,
        )
    }

    @Transactional
    fun markUsed(methodId: UUID) {
        val method = savedPaymentMethodRepository.findById(methodId).orElse(null) ?: return
        method.lastUsedAt = Instant.now(clock)
        method.lastAutopayAttemptAt = Instant.now(clock)
        method.updatedAt = Instant.now(clock)
        savedPaymentMethodRepository.save(method)
    }

    @Transactional
    fun expireBindingIntents() {
        val now = Instant.now(clock)
        cardBindingIntentRepository.findExpiredPendingIntents(now).forEach { intent ->
            intent.status = "EXPIRED"
            intent.updatedAt = Instant.now(clock)
            cardBindingIntentRepository.save(intent)
            log.info("Binding intent {} expired", intent.id)
        }
    }

    private fun createOrUpdateSavedMethod(
        user: User,
        providerPaymentMethodId: String,
        details: ProviderPaymentMethodDetails,
        bindingSource: BindingSource,
        consent: ConsentSnapshot,
        deviceId: String?,
    ): SavedPaymentMethod {
        val provider = resolveProvider()

        // Check for existing method by provider ID
        savedPaymentMethodRepository.findByProviderPaymentMethodId(providerPaymentMethodId)?.let { existing ->
            if (existing.status == SavedPaymentMethodStatus.ACTIVE) return existing
            // Reactivate if deactivated
            existing.status = SavedPaymentMethodStatus.ACTIVE
            existing.deactivationReason = null
            existing.activatedAt = Instant.now(clock)
            existing.updatedAt = Instant.now(clock)
            return savedPaymentMethodRepository.save(existing)
        }

        // Check for duplicate active card (same last4/type/expiry)
        if (details.cardLast4 != null && details.cardType != null &&
            details.cardExpiryMonth != null && details.cardExpiryYear != null) {
            savedPaymentMethodRepository.findActiveDuplicate(
                userId = user.id!!,
                cardType = details.cardType!!,
                cardLast4 = details.cardLast4!!,
                cardExpiryMonth = details.cardExpiryMonth!!,
                cardExpiryYear = details.cardExpiryYear!!,
            )?.let { existing ->
                return existing
            }
        }

        // Ensure auto-default for first card
        val hasActiveCards = savedPaymentMethodRepository.findActiveByUserId(user.id!!).isNotEmpty()

        val method = savedPaymentMethodRepository.save(
            SavedPaymentMethod(
                user = user,
                provider = provider,
                providerPaymentMethodId = providerPaymentMethodId,
                status = SavedPaymentMethodStatus.ACTIVE,
                bindingSource = bindingSource,
                cardType = details.cardType,
                cardLast4 = details.cardLast4,
                cardExpiryMonth = details.cardExpiryMonth,
                cardExpiryYear = details.cardExpiryYear,
                isDefault = !hasActiveCards, // first card becomes default
                consentGivenAt = consent.givenAt,
                consentSource = consent.source,
                consentIp = consent.ip,
                consentUserAgent = consent.userAgent,
                activatedAt = Instant.now(clock),
                deviceIdAtBinding = deviceId,
            )
        )

        return method
    }

    /**
     * Save payment method from T-Bank AUTHORIZED notification.
     * Called when Recurrent=Y was set on parent payment and RebillId is returned.
     *
     * For T-Bank, the RebillId is the providerPaymentMethodId (used in Charge).
     */
    @Transactional
    fun saveFromTBankNotification(
        userId: UUID,
        user: User,
        rebillId: String,
        cardId: String?,
        pan: String?,
        expDate: String?,
        deviceId: String?,
    ): SavedPaymentMethod {
        // Check if already exists
        savedPaymentMethodRepository.findByProviderPaymentMethodId(rebillId)?.let { existing ->
            if (existing.status == SavedPaymentMethodStatus.ACTIVE) return existing
        }

        val method = savedPaymentMethodRepository.save(
            SavedPaymentMethod(
                user = user,
                provider = resolveProvider(),
                providerPaymentMethodId = rebillId,
                paymentMethodType = PaymentMethodType.BANK_CARD,
                status = SavedPaymentMethodStatus.ACTIVE,
                usageType = UsageType.CIT_ONLY,
                bindingSource = BindingSource.PAYMENT,
                cardType = null,
                cardLast4 = pan?.takeLast(4),
                cardExpiryMonth = expDate?.take(2)?.toIntOrNull(),
                cardExpiryYear = expDate?.drop(2)?.toIntOrNull()?.let { 2000 + it },
                consentGivenAt = Instant.now(clock),
                consentSource = ConsentSource.PROFILE_BIND,
                activatedAt = Instant.now(clock),
                deviceIdAtBinding = deviceId,
            )
        )

        auditService.log(
            action = "CARD_SAVED_FROM_TBANK_NOTIFICATION",
            actorId = userId,
            entityType = "SAVED_PAYMENT_METHOD",
            entityId = method.id.toString(),
            metadata = objectMapper.writeValueAsString(mapOf("last4" to pan?.takeLast(4), "source" to "TBANK_NOTIFICATION")),
        )

        return method
    }

    private fun resolveProvider(): PaymentProvider =
        runCatching { PaymentProvider.valueOf(paymentFlowProperties.provider) }.getOrDefault(PaymentProvider.STUB)
}

sealed class FailureClassification {
    data class Definitive(val reason: PaymentMethodDeactivationReason) : FailureClassification()
    data object SoftDecline : FailureClassification()
    data object INVESTIGATE : FailureClassification()
}
