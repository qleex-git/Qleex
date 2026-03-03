package com.qleex.payments.provider

import java.util.UUID

data class CreatePaymentRequest(
    val idempotencyKey: UUID,
    val amountKopecks: Int,
    val description: String,
    val returnUrl: String,
    val metadata: Map<String, String> = emptyMap(),
)

data class CreatePaymentResponse(
    val externalId: String,
    val status: ProviderPaymentStatus,
    val confirmationUrl: String?,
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
}

data class ProviderPaymentDetails(
    val status: ProviderPaymentStatus,
    val amountKopecks: Int,
    val currency: String = "RUB",
    val metadata: Map<String, String> = emptyMap(),
    val recipientAccountId: String? = null, // null = skip check (STUB mode or field absent in response)
)

enum class ProviderRefundStatus { PENDING, SUCCEEDED, FAILED }

data class ProviderRefundDetails(
    val status: ProviderRefundStatus,
    val refundId: String,
)
