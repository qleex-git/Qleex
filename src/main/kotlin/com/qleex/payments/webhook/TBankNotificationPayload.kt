package com.qleex.payments.webhook

/**
 * Normalized internal DTO for T-Bank webhook notifications.
 * Reduces coupling between transport layer (flat JSON) and domain processing.
 */
data class TBankNotificationPayload(
    val terminalKey: String,
    val orderId: String,
    val success: Boolean,
    val status: String, // raw provider status
    val paymentId: Long,
    val errorCode: String,
    val amount: Long, // kopecks — Long not Int because Int.MAX_VALUE
                      // (~2.1 billion kopecks = ~21 475 RUB) overflows
                      // for any payment >= ~21 475 RUB. T-Bank sends
                      // Amount as a JSON integer that may exceed 32-bit.
    val cardId: Long?,
    val pan: String?,
    val expDate: String?, // MMYY
    val rebillId: String?,
    val token: String?,
    val data: Map<String, String>?,
)
