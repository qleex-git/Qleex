package com.qleex.payments.dto

import java.util.UUID

data class InitiatePaymentDto(
    val bookingId: UUID,
)
