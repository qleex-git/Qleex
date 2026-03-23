package com.qleex.bookings.policy

import com.qleex.bookings.enums.BookingStatus
import com.qleex.bookings.enums.BookingStatus.*
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.EnumSource

class BookingLifecyclePolicyTest {

    private val policy = BookingLifecyclePolicy()

    // --- Terminal states ---

    @Test
    fun `COMPLETED is terminal`() = assertTrue(policy.isTerminal(COMPLETED))

    @Test
    fun `NO_SHOW is terminal`() = assertTrue(policy.isTerminal(NO_SHOW))

    @Test
    fun `CANCELLED is terminal`() = assertTrue(policy.isTerminal(CANCELLED))

    @Test
    fun `PENDING is not terminal`() = assertFalse(policy.isTerminal(PENDING))

    @Test
    fun `CONFIRMED is not terminal`() = assertFalse(policy.isTerminal(CONFIRMED))

    // --- Valid transitions ---

    @Test
    fun `PENDING to CONFIRMED by MASTER is allowed`() {
        val result = policy.validateTransition(PENDING, CONFIRMED, TransitionActor.MASTER)
        assertInstanceOf(TransitionResult.Allowed::class.java, result)
    }

    @Test
    fun `PENDING to CANCELLED by CLIENT is allowed`() {
        val result = policy.validateTransition(PENDING, CANCELLED, TransitionActor.CLIENT)
        assertInstanceOf(TransitionResult.Allowed::class.java, result)
    }

    @Test
    fun `CONFIRMED to CLIENT_ARRIVED by MASTER is allowed`() {
        val result = policy.validateTransition(CONFIRMED, CLIENT_ARRIVED, TransitionActor.MASTER)
        assertInstanceOf(TransitionResult.Allowed::class.java, result)
    }

    @Test
    fun `CONFIRMED to COMPLETED by MASTER is allowed`() {
        val result = policy.validateTransition(CONFIRMED, COMPLETED, TransitionActor.MASTER)
        assertInstanceOf(TransitionResult.Allowed::class.java, result)
    }

    @Test
    fun `CONFIRMED to NO_SHOW by MASTER is allowed`() {
        val result = policy.validateTransition(CONFIRMED, NO_SHOW, TransitionActor.MASTER)
        assertInstanceOf(TransitionResult.Allowed::class.java, result)
    }

    @Test
    fun `CLIENT_ARRIVED to COMPLETED by MASTER is allowed`() {
        val result = policy.validateTransition(CLIENT_ARRIVED, COMPLETED, TransitionActor.MASTER)
        assertInstanceOf(TransitionResult.Allowed::class.java, result)
    }

    // --- Invalid transitions ---

    @Test
    fun `PENDING to COMPLETED is rejected`() {
        val result = policy.validateTransition(PENDING, COMPLETED, TransitionActor.MASTER)
        assertInstanceOf(TransitionResult.Rejected::class.java, result)
    }

    @Test
    fun `CONFIRMED to CONFIRMED by CLIENT is rejected`() {
        val result = policy.validateTransition(CONFIRMED, CONFIRMED, TransitionActor.CLIENT)
        assertInstanceOf(TransitionResult.AlreadyInState::class.java, result)
    }

    @Test
    fun `COMPLETED to anything is rejected (terminal)`() {
        val result = policy.validateTransition(COMPLETED, CANCELLED, TransitionActor.SYSTEM)
        assertInstanceOf(TransitionResult.Rejected::class.java, result)
    }

    @Test
    fun `CLIENT cannot confirm`() {
        val result = policy.validateTransition(PENDING, CONFIRMED, TransitionActor.CLIENT)
        assertInstanceOf(TransitionResult.Rejected::class.java, result)
    }

    @Test
    fun `CLIENT cannot mark no-show`() {
        val result = policy.validateTransition(CONFIRMED, NO_SHOW, TransitionActor.CLIENT)
        assertInstanceOf(TransitionResult.Rejected::class.java, result)
    }

    // --- Idempotency ---

    @Test
    fun `same status returns AlreadyInState`() {
        val result = policy.validateTransition(PENDING, PENDING, TransitionActor.MASTER)
        assertInstanceOf(TransitionResult.AlreadyInState::class.java, result)
    }

    // --- Reschedule ---

    @Test
    fun `canReschedule from PENDING with count 0`() {
        assertTrue(policy.canReschedule(PENDING, 0, 2))
    }

    @Test
    fun `canReschedule from CONFIRMED with count 1`() {
        assertTrue(policy.canReschedule(CONFIRMED, 1, 2))
    }

    @Test
    fun `cannotReschedule at max count`() {
        assertFalse(policy.canReschedule(PENDING, 2, 2))
    }

    @Test
    fun `cannotReschedule from COMPLETED`() {
        assertFalse(policy.canReschedule(COMPLETED, 0, 2))
    }
}
