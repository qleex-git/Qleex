package com.qleex.payments.dto

data class CreateTipDto(
    val amountRubles: Int? = null,
    val savedPaymentMethodId: java.util.UUID? = null,
    val deviceId: String? = null,
)
