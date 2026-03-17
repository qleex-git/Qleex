package com.qleex.payments.payout.dto

import com.qleex.payments.enums.PayoutMethod
import jakarta.validation.constraints.NotNull
import jakarta.validation.constraints.Pattern

data class UpdatePayoutSettingsDto(
    @field:NotNull
    val method: PayoutMethod,

    @field:Pattern(regexp = "^\\d{10,12}$", message = "INN must be 10-12 digits")
    val inn: String? = null,

    @field:Pattern(regexp = "^\\+7\\d{10}$", message = "Phone must be in +7XXXXXXXXXX format")
    val phone: String? = null,

    @field:Pattern(regexp = "^\\d{16}$", message = "Card number must be 16 digits")
    val cardNumber: String? = null,

    @field:Pattern(regexp = "^\\d{20}$", message = "Bank account must be 20 digits")
    val bankAccount: String? = null,

    @field:Pattern(regexp = "^\\d{9}$", message = "BIK must be 9 digits")
    val bik: String? = null,

    val isSelfEmployed: Boolean = false,
)
