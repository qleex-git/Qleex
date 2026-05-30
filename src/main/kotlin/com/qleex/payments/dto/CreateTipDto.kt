package com.qleex.payments.dto

import jakarta.validation.constraints.Max
import jakarta.validation.constraints.Min
import jakarta.validation.constraints.Size

// Defense-in-depth on the body: TipCommandService also enforces TIP_MIN/MAX
// imperatively, so violating this bound is caught twice.
data class CreateTipDto(
    @field:Min(1)
    @field:Max(10_000)
    val amountRubles: Long? = null,
    val savedPaymentMethodId: java.util.UUID? = null,
    @field:Size(max = 128)
    val deviceId: String? = null,
)
