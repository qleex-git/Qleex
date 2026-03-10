package com.qleex.payments.dto

import java.util.UUID

data class BindCardResponseDto(
    val intentId: UUID,
    val confirmationUrl: String?,
)
