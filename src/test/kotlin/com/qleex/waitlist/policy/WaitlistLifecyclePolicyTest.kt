package com.qleex.waitlist.policy

import com.qleex.waitlist.enums.WaitlistEntryStatus
import com.qleex.waitlist.enums.WaitlistEntryStatus.*
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.EnumSource

class WaitlistLifecyclePolicyTest {

    private val policy = WaitlistLifecyclePolicy()

    // --- Allowed transitions ---

    @Test
    fun `ACTIVE to OFFERED is allowed`() {
        val result = policy.validateTransition(ACTIVE, OFFERED)
        assertInstanceOf(WaitlistTransitionResult.Allowed::class.java, result)
    }

    @Test
    fun `ACTIVE to BOOKED is allowed`() {
        val result = policy.validateTransition(ACTIVE, BOOKED)
        assertInstanceOf(WaitlistTransitionResult.Allowed::class.java, result)
    }

    @Test
    fun `ACTIVE to CANCELLED is allowed`() {
        val result = policy.validateTransition(ACTIVE, CANCELLED)
        assertInstanceOf(WaitlistTransitionResult.Allowed::class.java, result)
    }

    @Test
    fun `ACTIVE to EXPIRED is allowed`() {
        val result = policy.validateTransition(ACTIVE, EXPIRED)
        assertInstanceOf(WaitlistTransitionResult.Allowed::class.java, result)
    }

    @Test
    fun `OFFERED to BOOKED is allowed`() {
        val result = policy.validateTransition(OFFERED, BOOKED)
        assertInstanceOf(WaitlistTransitionResult.Allowed::class.java, result)
    }

    @Test
    fun `OFFERED to CANCELLED is allowed`() {
        val result = policy.validateTransition(OFFERED, CANCELLED)
        assertInstanceOf(WaitlistTransitionResult.Allowed::class.java, result)
    }

    @Test
    fun `OFFERED to EXPIRED is allowed`() {
        val result = policy.validateTransition(OFFERED, EXPIRED)
        assertInstanceOf(WaitlistTransitionResult.Allowed::class.java, result)
    }

    // --- Disallowed transitions ---

    @Test
    fun `BOOKED to ACTIVE is rejected (terminal)`() {
        val result = policy.validateTransition(BOOKED, ACTIVE)
        assertInstanceOf(WaitlistTransitionResult.Rejected::class.java, result)
        assertTrue((result as WaitlistTransitionResult.Rejected).reason.contains("terminal state"))
    }

    @Test
    fun `EXPIRED to OFFERED is rejected (terminal)`() {
        val result = policy.validateTransition(EXPIRED, OFFERED)
        assertInstanceOf(WaitlistTransitionResult.Rejected::class.java, result)
        assertTrue((result as WaitlistTransitionResult.Rejected).reason.contains("terminal state"))
    }

    @Test
    fun `OFFERED to ACTIVE is rejected`() {
        val result = policy.validateTransition(OFFERED, ACTIVE)
        assertInstanceOf(WaitlistTransitionResult.Rejected::class.java, result)
        assertTrue((result as WaitlistTransitionResult.Rejected).reason.contains("not allowed"))
    }

    @Test
    fun `CANCELLED to ACTIVE is rejected (terminal)`() {
        val result = policy.validateTransition(CANCELLED, ACTIVE)
        assertInstanceOf(WaitlistTransitionResult.Rejected::class.java, result)
        assertTrue((result as WaitlistTransitionResult.Rejected).reason.contains("terminal state"))
    }

    // --- Same-state (AlreadyInState) ---

    @ParameterizedTest
    @EnumSource(WaitlistEntryStatus::class)
    fun `same status returns AlreadyInState for all statuses`(status: WaitlistEntryStatus) {
        val result = policy.validateTransition(status, status)
        assertInstanceOf(WaitlistTransitionResult.AlreadyInState::class.java, result)
    }

    // --- isTerminal ---

    @Test
    fun `BOOKED is terminal`() = assertTrue(policy.isTerminal(BOOKED))

    @Test
    fun `CANCELLED is terminal`() = assertTrue(policy.isTerminal(CANCELLED))

    @Test
    fun `EXPIRED is terminal`() = assertTrue(policy.isTerminal(EXPIRED))

    @Test
    fun `ACTIVE is not terminal`() = assertFalse(policy.isTerminal(ACTIVE))

    @Test
    fun `OFFERED is not terminal`() = assertFalse(policy.isTerminal(OFFERED))

    // --- canOffer ---

    @Test
    fun `canOffer ACTIVE returns true`() = assertTrue(policy.canOffer(ACTIVE))

    @Test
    fun `canOffer OFFERED returns false`() = assertFalse(policy.canOffer(OFFERED))

    @Test
    fun `canOffer BOOKED returns false`() = assertFalse(policy.canOffer(BOOKED))

    @Test
    fun `canOffer CANCELLED returns false`() = assertFalse(policy.canOffer(CANCELLED))

    @Test
    fun `canOffer EXPIRED returns false`() = assertFalse(policy.canOffer(EXPIRED))

    // --- canCancel ---

    @Test
    fun `canCancel ACTIVE returns true`() = assertTrue(policy.canCancel(ACTIVE))

    @Test
    fun `canCancel OFFERED returns true`() = assertTrue(policy.canCancel(OFFERED))

    @Test
    fun `canCancel BOOKED returns false`() = assertFalse(policy.canCancel(BOOKED))

    @Test
    fun `canCancel CANCELLED returns false`() = assertFalse(policy.canCancel(CANCELLED))

    @Test
    fun `canCancel EXPIRED returns false`() = assertFalse(policy.canCancel(EXPIRED))
}
