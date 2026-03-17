package com.qleex.payments.payout.dto

import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.Size

data class RejectPayoutSettingsDto(
    @field:NotBlank(message = "Reason is required")
    @field:Size(max = 500)
    val reason: String,
)
