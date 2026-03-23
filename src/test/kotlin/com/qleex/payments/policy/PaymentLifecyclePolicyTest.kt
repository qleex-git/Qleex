package com.qleex.payments.policy

import com.qleex.payments.enums.PaymentStatus
import com.qleex.payments.enums.PaymentStatus.*
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class PaymentLifecyclePolicyTest {

    private val policy = PaymentLifecyclePolicy()

    @Test fun `canCapture is true for AUTHORIZED`() = assertTrue(policy.canCapture(AUTHORIZED))
    @Test fun `canCapture is false for PENDING`() = assertFalse(policy.canCapture(PENDING))
    @Test fun `canCapture is false for CAPTURED`() = assertFalse(policy.canCapture(CAPTURED))
    @Test fun `canCapture is false for CREATING`() = assertFalse(policy.canCapture(CREATING))

    @Test fun `canVoid is true for AUTHORIZED`() = assertTrue(policy.canVoid(AUTHORIZED))
    @Test fun `canVoid is false for CAPTURED`() = assertFalse(policy.canVoid(CAPTURED))
    @Test fun `canVoid is false for CREATING`() = assertFalse(policy.canVoid(CREATING))

    @Test fun `canRefund is true for CAPTURED`() = assertTrue(policy.canRefund(CAPTURED))
    @Test fun `canRefund is false for AUTHORIZED`() = assertFalse(policy.canRefund(AUTHORIZED))
    @Test fun `canRefund is false for FAILED`() = assertFalse(policy.canRefund(FAILED))

    @Test fun `CAPTURED is terminal`() = assertTrue(policy.isTerminal(CAPTURED))
    @Test fun `REFUNDED is terminal`() = assertTrue(policy.isTerminal(REFUNDED))
    @Test fun `FAILED is terminal`() = assertTrue(policy.isTerminal(FAILED))
    @Test fun `CANCELED is terminal`() = assertTrue(policy.isTerminal(CANCELED))
    @Test fun `CREATING is not terminal`() = assertFalse(policy.isTerminal(CREATING))
    @Test fun `AUTHORIZED is not terminal`() = assertFalse(policy.isTerminal(AUTHORIZED))

    @Test fun `resolveTerminalAction for AUTHORIZED`() =
        assertEquals(PaymentAction.CAPTURE_OR_VOID, policy.resolveTerminalAction(AUTHORIZED))
    @Test fun `resolveTerminalAction for CAPTURED`() =
        assertEquals(PaymentAction.REFUND_POSSIBLE, policy.resolveTerminalAction(CAPTURED))
    @Test fun `resolveTerminalAction for CREATING`() =
        assertEquals(PaymentAction.WAIT, policy.resolveTerminalAction(CREATING))
    @Test fun `resolveTerminalAction for FAILED`() =
        assertEquals(PaymentAction.NO_ACTION, policy.resolveTerminalAction(FAILED))
}
