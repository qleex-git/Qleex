package com.qleex.payments.dto

import com.qleex.payments.enums.PaymentStatus
import java.util.UUID

data class TipResultDto(
    val paymentId: UUID,
    val confirmationUrl: String?,
    val status: PaymentStatus,
    val amountRubles: Int,
)
