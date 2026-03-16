package com.qleex.payments

sealed interface PaymentAction {
    data object CaptureFull : PaymentAction
    data class CaptureDeposit(val amountKopecks: Int) : PaymentAction
    data object VoidAuth : PaymentAction
    data class RefundFull(val amountKopecks: Int) : PaymentAction
    data class RefundPartial(val refundKopecks: Int) : PaymentAction
    data object NoAction : PaymentAction
}
