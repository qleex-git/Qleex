package com.qleex.auth.dto

import com.qleex.auth.sender.DeliveryChannel
import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.Size

data class PhoneOtpRequestDto(
    @field:NotBlank
    @field:Size(max = 20)
    val phone: String,
    val channel: DeliveryChannel? = null,
)
