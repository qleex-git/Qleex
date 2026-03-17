package com.qleex.payments.payout.dto

import com.qleex.payments.enums.PayoutMethod
import com.qleex.payments.payout.enums.VerificationStatus
import java.time.Instant

data class PayoutSettingsDto(
    val method: PayoutMethod,
    val maskedCard: String?,
    val maskedAccount: String?,
    val maskedPhone: String?,
    val maskedInn: String?,
    val bik: String?,
    val isSelfEmployed: Boolean,
    val verificationStatus: VerificationStatus,
    val verifiedAt: Instant?,
    val verificationError: String?,
)
