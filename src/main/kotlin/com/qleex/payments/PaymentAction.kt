package com.qleex.payments

sealed interface PaymentAction {
    data object CaptureFull : PaymentAction
    data class CaptureDeposit(val amountKopecks: Long) : PaymentAction
    data object VoidAuth : PaymentAction
    data class RefundFull(val amountKopecks: Long) : PaymentAction
    data class RefundPartial(val refundKopecks: Long) : PaymentAction
    data object NoAction : PaymentAction
}
