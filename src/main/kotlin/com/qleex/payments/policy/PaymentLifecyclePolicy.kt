package com.qleex.payments.policy

import com.qleex.payments.enums.PaymentStatus
import com.qleex.payments.enums.PaymentStatus.AUTHORIZED
import com.qleex.payments.enums.PaymentStatus.CANCELED
import com.qleex.payments.enums.PaymentStatus.CAPTURED
import com.qleex.payments.enums.PaymentStatus.CREATING
import com.qleex.payments.enums.PaymentStatus.FAILED
import com.qleex.payments.enums.PaymentStatus.PENDING
import com.qleex.payments.enums.PaymentStatus.REFUNDED

/**
 * Pure domain rules for payment state transitions.
 * No Spring, no I/O — unit-testable with no dependencies.
 */
class PaymentLifecyclePolicy {

    fun canCapture(status: PaymentStatus): Boolean = status == AUTHORIZED

    fun canVoid(status: PaymentStatus): Boolean = status == AUTHORIZED

    fun canRefund(status: PaymentStatus): Boolean = status == CAPTURED

    fun isTerminal(status: PaymentStatus): Boolean = status in setOf(CAPTURED, REFUNDED, FAILED, CANCELED)

    fun resolveTerminalAction(status: PaymentStatus): PaymentAction = when (status) {
        AUTHORIZED -> PaymentAction.CAPTURE_OR_VOID
        CAPTURED -> PaymentAction.REFUND_POSSIBLE
        CREATING, PENDING -> PaymentAction.WAIT
        REFUNDED, FAILED, CANCELED -> PaymentAction.NO_ACTION
    }
}

enum class PaymentAction {
    CAPTURE_OR_VOID,
    REFUND_POSSIBLE,
    WAIT,
    NO_ACTION,
}
