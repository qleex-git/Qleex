package com.qleex.payments.dto

import java.util.UUID

data class BindingStatusDto(
    val intentId: UUID,
    val status: String,
    val savedPaymentMethodId: UUID? = null,
)
