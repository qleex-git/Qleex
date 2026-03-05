package com.qleex.auth.dto

import com.qleex.auth.sender.DeliveryChannel
import jakarta.validation.constraints.NotBlank

data class PhoneOtpRequestDto(
    @field:NotBlank
    val phone: String,
    val channel: DeliveryChannel? = null,
)
