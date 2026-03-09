package com.qleex.payments.dto

import java.util.UUID

data class TipEventData(
    val tipPaymentId: UUID,
    val bookingId: UUID,
    val masterId: UUID,
    val masterChatId: Long?,
    val clientName: String?,
    val amountRubles: Int,
    val serviceName: String,
)
