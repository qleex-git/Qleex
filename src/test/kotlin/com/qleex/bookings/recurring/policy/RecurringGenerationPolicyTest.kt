package com.qleex.bookings.recurring.policy

import com.qleex.bookings.recurring.enums.SeriesCancellationReason
import com.qleex.bookings.recurring.policy.RecurringGenerationPolicy.ContinuationDecision
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import java.time.LocalDate

class RecurringGenerationPolicyTest {

    private val policy = RecurringGenerationPolicy()

    // --- evaluateSeriesContinuation ---

    @Test
    fun `master inactive returns Cancel MASTER_INACTIVE`() {
        val result = policy.evaluateSeriesContinuation(
            masterActive = false, serviceActive = true, consecutiveSkips = 0, recentNoShowCount = 0,
        )
        assertInstanceOf(ContinuationDecision.Cancel::class.java, result)
        assertEquals(SeriesCancellationReason.MASTER_INACTIVE, (result as ContinuationDecision.Cancel).reason)
    }

    @Test
    fun `service inactive returns Cancel SERVICE_INACTIVE`() {
        val result = policy.evaluateSeriesContinuation(
            masterActive = true, serviceActive = false, consecutiveSkips = 0, recentNoShowCount = 0,
        )
        assertInstanceOf(ContinuationDecision.Cancel::class.java, result)
        assertEquals(SeriesCancellationReason.SERVICE_INACTIVE, (result as ContinuationDecision.Cancel).reason)
    }

    @Test
    fun `recent no-shows at threshold returns Cancel NO_SHOW_POLICY`() {
        val result = policy.evaluateSeriesContinuation(
            masterActive = true, serviceActive = true, consecutiveSkips = 0, recentNoShowCount = 3,
        )
        assertInstanceOf(ContinuationDecision.Cancel::class.java, result)
        assertEquals(SeriesCancellationReason.NO_SHOW_POLICY, (result as ContinuationDecision.Cancel).reason)
    }

    @Test
    fun `consecutive skips at max returns Cancel UNGENERATABLE`() {
        val result = policy.evaluateSeriesContinuation(
            masterActive = true, serviceActive = true, consecutiveSkips = 8, recentNoShowCount = 0,
        )
        assertInstanceOf(ContinuationDecision.Cancel::class.java, result)
        assertEquals(SeriesCancellationReason.UNGENERATABLE, (result as ContinuationDecision.Cancel).reason)
    }

    @Test
    fun `all active and below thresholds returns Continue`() {
        val result = policy.evaluateSeriesContinuation(
            masterActive = true, serviceActive = true, consecutiveSkips = 0, recentNoShowCount = 0,
        )
        assertInstanceOf(ContinuationDecision.Continue::class.java, result)
    }

    // --- Priority ---

    @Test
    fun `master inactive takes priority over service inactive`() {
        val result = policy.evaluateSeriesContinuation(
            masterActive = false, serviceActive = false, consecutiveSkips = 10, recentNoShowCount = 10,
        )
        assertInstanceOf(ContinuationDecision.Cancel::class.java, result)
        assertEquals(SeriesCancellationReason.MASTER_INACTIVE, (result as ContinuationDecision.Cancel).reason)
    }

    @Test
    fun `service inactive takes priority over no-show policy`() {
        val result = policy.evaluateSeriesContinuation(
            masterActive = true, serviceActive = false, consecutiveSkips = 10, recentNoShowCount = 10,
        )
        assertInstanceOf(ContinuationDecision.Cancel::class.java, result)
        assertEquals(SeriesCancellationReason.SERVICE_INACTIVE, (result as ContinuationDecision.Cancel).reason)
    }

    @Test
    fun `no-show policy takes priority over ungeneratable`() {
        val result = policy.evaluateSeriesContinuation(
            masterActive = true, serviceActive = true, consecutiveSkips = 10, recentNoShowCount = 5,
        )
        assertInstanceOf(ContinuationDecision.Cancel::class.java, result)
        assertEquals(SeriesCancellationReason.NO_SHOW_POLICY, (result as ContinuationDecision.Cancel).reason)
    }

    // --- Boundary values ---

    @Test
    fun `consecutive skips one below max returns Continue`() {
        val result = policy.evaluateSeriesContinuation(
            masterActive = true, serviceActive = true, consecutiveSkips = 7, recentNoShowCount = 0,
        )
        assertInstanceOf(ContinuationDecision.Continue::class.java, result)
    }

    @Test
    fun `consecutive skips at max returns Cancel`() {
        val result = policy.evaluateSeriesContinuation(
            masterActive = true, serviceActive = true, consecutiveSkips = 8, recentNoShowCount = 0,
        )
        assertInstanceOf(ContinuationDecision.Cancel::class.java, result)
        assertEquals(SeriesCancellationReason.UNGENERATABLE, (result as ContinuationDecision.Cancel).reason)
    }

    @Test
    fun `no-shows one below threshold returns Continue`() {
        val result = policy.evaluateSeriesContinuation(
            masterActive = true, serviceActive = true, consecutiveSkips = 0, recentNoShowCount = 2,
        )
        assertInstanceOf(ContinuationDecision.Continue::class.java, result)
    }

    @Test
    fun `no-shows at threshold returns Cancel`() {
        val result = policy.evaluateSeriesContinuation(
            masterActive = true, serviceActive = true, consecutiveSkips = 0, recentNoShowCount = 3,
        )
        assertInstanceOf(ContinuationDecision.Cancel::class.java, result)
        assertEquals(SeriesCancellationReason.NO_SHOW_POLICY, (result as ContinuationDecision.Cancel).reason)
    }

    // --- Custom thresholds ---

    @Test
    fun `custom thresholds are respected`() {
        val custom = RecurringGenerationPolicy(maxConsecutiveSkips = 2, noShowBlockThreshold = 1)
        val result = custom.evaluateSeriesContinuation(
            masterActive = true, serviceActive = true, consecutiveSkips = 2, recentNoShowCount = 0,
        )
        assertInstanceOf(ContinuationDecision.Cancel::class.java, result)
        assertEquals(SeriesCancellationReason.UNGENERATABLE, (result as ContinuationDecision.Cancel).reason)
    }

    @Test
    fun `custom no-show threshold of 1 cancels at 1`() {
        val custom = RecurringGenerationPolicy(noShowBlockThreshold = 1)
        val result = custom.evaluateSeriesContinuation(
            masterActive = true, serviceActive = true, consecutiveSkips = 0, recentNoShowCount = 1,
        )
        assertInstanceOf(ContinuationDecision.Cancel::class.java, result)
        assertEquals(SeriesCancellationReason.NO_SHOW_POLICY, (result as ContinuationDecision.Cancel).reason)
    }

    // --- isExpired ---

    @Test
    fun `date after endsOn is expired`() {
        val endsOn = LocalDate.of(2026, 3, 31)
        assertTrue(policy.isExpired(LocalDate.of(2026, 4, 1), endsOn))
    }

    @Test
    fun `date equal to endsOn is not expired`() {
        val endsOn = LocalDate.of(2026, 3, 31)
        assertFalse(policy.isExpired(LocalDate.of(2026, 3, 31), endsOn))
    }

    @Test
    fun `date before endsOn is not expired`() {
        val endsOn = LocalDate.of(2026, 3, 31)
        assertFalse(policy.isExpired(LocalDate.of(2026, 3, 30), endsOn))
    }

    @Test
    fun `endsOn null means never expired`() {
        assertFalse(policy.isExpired(LocalDate.of(2099, 12, 31), null))
    }
}
