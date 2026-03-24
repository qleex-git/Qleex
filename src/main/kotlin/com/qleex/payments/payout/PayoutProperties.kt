package com.qleex.payments.payout

import org.springframework.boot.context.properties.ConfigurationProperties
import org.springframework.validation.annotation.Validated

@Validated
@ConfigurationProperties(prefix = "app.payouts")
data class PayoutProperties(
    val enabled: Boolean = false,
    val provider: String = "STUB",
    val holdHours: Long = 24,
    val schedulerIntervalMs: Long = 1800000,
    val reconcileIntervalMs: Long = 300000,
    val batchSize: Int = 50,
    val encryptionKey: String = "",
    val stubMode: StubPayoutMode = StubPayoutMode.IMMEDIATE_SUCCESS,
)
