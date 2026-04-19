package com.qleex.payments.payout

import com.qleex.payments.payout.enums.PayoutFlowType

interface PayoutProviderPort {
    fun submitPayout(request: SubmitPayoutRequest): SubmitPayoutResponse
    fun getOperationStatus(operationId: String): ProviderPayoutStatusResponse
}

data class SubmitPayoutRequest(
    val operationKey: String,
    val amountKopecks: Long,
    val recipientCard: String?,
    val recipientAccount: String?,
    val recipientBik: String?,
    val recipientPhone: String?,
    val recipientInn: String?,
    val flowType: PayoutFlowType,
    val description: String,
    val metadata: Map<String, String> = emptyMap(),
)

data class SubmitPayoutResponse(
    val providerPayoutId: String,
    val status: ProviderPayoutStatus,
    val batchId: String? = null,
    val correlationId: String? = null,
)

data class ProviderPayoutStatusResponse(
    val status: ProviderPayoutStatus,
    val errorMessage: String? = null,
)

enum class ProviderPayoutStatus {
    PENDING,
    PROCESSING,
    SUCCEEDED,
    FAILED,
}
