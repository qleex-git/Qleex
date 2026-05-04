package com.qleex.payments.dto

import com.qleex.payments.enums.PaymentStatus
import java.util.UUID

// F58: amountRubles widened to Long.
data class TipResultDto(
    val paymentId: UUID,
    val confirmationUrl: String?,
    val status: PaymentStatus,
    val amountRubles: Long,
)
