package com.qleex.payments.provider

import java.time.Instant
import java.util.UUID

data class CreatePaymentRequest(
    val idempotencyKey: UUID,
    val amountKopecks: Int,
    val description: String,
    val returnUrl: String,
    val metadata: Map<String, String> = emptyMap(),
    val savePaymentMethod: Boolean = false,
    val paymentMethodId: String? = null,
    val merchantCustomerId: String? = null,
    val capture: Boolean = true,
)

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
    val amountKopecks: Int,
)

data class RefundResponse(
    val refundId: String,
    val status: String,
)

enum class ProviderPaymentStatus {
    PENDING,
    SUCCEEDED,
    CANCELED,
    WAITING_FOR_CAPTURE,
}

data class ProviderPaymentDetails(
    val status: ProviderPaymentStatus,
    val amountKopecks: Int,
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
