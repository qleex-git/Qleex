package com.qleex.payments

import java.util.UUID

data class InitiateDepositResult(
    val paymentId: UUID,
    val confirmationUrl: String?,
    val autopayCompleted: Boolean = false,
    val requiresReconfirmation: Boolean = false,
    val reconfirmationIntentId: UUID? = null,
)

data class DepositOptions(
    val savedPaymentMethodId: UUID? = null,
    val savePaymentMethod: Boolean = false,
    val deviceId: String? = null,
    val userId: UUID? = null,
    val clientIp: String? = null,
    val userAgent: String? = null,
) {
    init {
        require(!(savedPaymentMethodId != null && savePaymentMethod)) {
            "Cannot save payment method when using already saved card"
        }
        require(!(savedPaymentMethodId != null && userId == null)) {
            "userId required when using saved payment method"
        }
    }
    companion object { val NONE = DepositOptions() }
}

data class TipOptions(
    val savedPaymentMethodId: UUID? = null,
    val deviceId: String? = null,
    val userId: UUID? = null,
    val clientIp: String? = null,
    val userAgent: String? = null,
) {
    companion object { val NONE = TipOptions() }
}

sealed class DepositFlow {
    data object RedirectPlain : DepositFlow()
    data object RedirectSaveDuringPay : DepositFlow()
    data class AutopaySavedMethod(val method: com.qleex.payments.entity.SavedPaymentMethod) : DepositFlow()
    data class ReconfirmationRequired(val method: com.qleex.payments.entity.SavedPaymentMethod) : DepositFlow()
}
