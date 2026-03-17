package com.qleex.payments.webhook

/**
 * Normalized internal DTO for T-Bank webhook notifications.
 * Reduces coupling between transport layer (flat JSON) and domain processing.
 */
data class TBankNotificationPayload(
    val terminalKey: String,
    val orderId: String,
    val success: Boolean,
    val status: String,          // raw provider status
    val paymentId: Long,
    val errorCode: String,
    val amount: Int,             // kopecks
    val cardId: Long?,
    val pan: String?,
    val expDate: String?,        // MMYY
    val rebillId: String?,
    val token: String?,
    val data: Map<String, String>?,
)
