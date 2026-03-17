package com.qleex.payments.admin.dto

import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.Size

data class ForcePaymentActionDto(
    @field:NotBlank(message = "Reason is required")
    @field:Size(max = 500)
    val reason: String,
)
