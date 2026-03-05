package com.qleex.auth.dto

import com.qleex.auth.sender.DeliveryChannel

data class PhoneOtpResponseDto(
    val deliveryChannel: DeliveryChannel,
    val cooldownSeconds: Int,
    val expiresInSeconds: Int,
)
