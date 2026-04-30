package com.qleex.payments.provider

import com.qleex.payments.fiscal.Receipt
import com.qleex.payments.fiscal.ReceiptItem
import com.qleex.payments.fiscal.ReceiptTaxation
import com.qleex.payments.fiscal.ReceiptTaxRate
import com.qleex.payments.fiscal.ReceiptPaymentMethod
import com.qleex.payments.fiscal.ReceiptPaymentObject

import java.time.Instant
import java.util.UUID

data class CreatePaymentRequest(
    val idempotencyKey: UUID,
    val amountKopecks: Long,
    val description: String,
    val returnUrl: String,
    val metadata: Map<String, String> = emptyMap(),
    val savePaymentMethod: Boolean = false,
    val paymentMethodId: String? = null,
    val merchantCustomerId: String? = null,
    val capture: Boolean = true,
    val operationContext: OperationContext? = null,
    /**
     * 54-ФЗ онлайн-чек: передаётся ОФД (через эквайринг) при init.
     * null → провайдер не пробивает чек (legacy режим, fallback).
     */
    val receipt: Receipt? = null,
)

/**
 * COF (Credential-on-File) operation context for T-Bank OperationInitiatorType.
 * Other providers may ignore this field.
 */
enum class OperationContext {
    /** Обычный платёж без сохранения карты → T-Bank "0" */
    STANDARD,

    /** Первый платёж + сохранение карты (CIT CC) → T-Bank "1" */
    FIRST_CARD_SAVE,

    /** Повторный платёж saved card, клиент инициировал (CIT COF) → T-Bank "2" */
    RETURNING_CUSTOMER,

    /** Автоплатёж подписки (MIT Recurring) → T-Bank "R" */
    RECURRING,

    /** Чаевые post-service (MIT Delayed) → T-Bank "D" */
    DELAYED_CHARGE,

    /** No-show штраф (MIT No-Show) → T-Bank "N" */
    NO_SHOW,
}

data class CreatePaymentResponse(
    val externalId: String,
    val status: ProviderPaymentStatus,
    val confirmationUrl: String?,
    val paymentMethodSaved: Boolean = false,
    val paymentMethodId: String? = null,
    val expiresAt: Instant? = null,
)

data class RefundRequest(
    val idempotencyKey: UUID,
    val externalId: String,
    val amountKopecks: Long,
    /**
     * Возвратный 54-ФЗ чек. Items должны соответствовать возвращаемой сумме.
     * null → провайдер не пробивает возвратный чек (legacy режим, fallback).
     */
    val receipt: Receipt? = null,
)

data class RefundResponse(
    val refundId: String,
    val status: ProviderRefundStatus,
)

enum class ProviderPaymentStatus {
    PENDING,
    SUCCEEDED,
    CANCELED,
    WAITING_FOR_CAPTURE,
}

data class ProviderPaymentDetails(
    val status: ProviderPaymentStatus,
    val amountKopecks: Long,
    val currency: String = "RUB",
    val metadata: Map<String, String> = emptyMap(),
    val recipientAccountId: String? = null, // null = skip check (STUB mode or field absent in response)
    val expiresAt: java.time.Instant? = null, // hold expiry for WAITING_FOR_CAPTURE (source of truth from provider)
)

enum class ProviderRefundStatus { PENDING, SUCCEEDED, FAILED }

data class ProviderRefundDetails(
    val status: ProviderRefundStatus,
    val refundId: String,
)

data class BindCardRequest(
    val idempotencyKey: UUID,
    val returnUrl: String,
    val merchantCustomerId: String,
)

data class BindCardResponse(
    val externalPaymentId: String,
    val confirmationUrl: String?,
)

data class CaptureResult(val externalId: String, val status: ProviderPaymentStatus)
data class CancelResult(val externalId: String, val status: ProviderPaymentStatus)

data class ProviderPaymentMethodDetails(
    val paymentMethodId: String,
    val active: Boolean,
    val cardType: String? = null,
    val cardLast4: String? = null,
    val cardExpiryMonth: Int? = null,
    val cardExpiryYear: Int? = null,
)

