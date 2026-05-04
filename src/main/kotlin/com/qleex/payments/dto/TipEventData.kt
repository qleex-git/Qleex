package com.qleex.payments.dto

import java.util.UUID

// F58: `amountRubles` widened to Long for project-wide money convention.
// CreateTipDto currently caps tips at 10,000 RUB but the outbox event flows
// to schedulers/notifications that should not depend on the cap holding.
data class TipEventData(
    val tipPaymentId: UUID,
    val bookingId: UUID,
    val masterId: UUID,
    val masterChatId: Long?,
    val clientName: String?,
    val amountRubles: Long,
    val serviceName: String,
)
