package com.qleex.retention

import com.qleex.retention.RebookIntervalResolver.IntervalSource
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

/**
 * The precedence rule itself, isolated from any I/O.
 */
class RebookIntervalResolverTest {

    @Test
    fun `observed interval wins over service cadence`() {
        val r = RebookIntervalResolver.resolve(observedIntervalDays = 20, serviceCadenceDays = 42)
        assertEquals(20, r?.days)
        assertEquals(IntervalSource.OBSERVED, r?.source)
    }

    @Test
    fun `service cadence used when no observed interval`() {
        val r = RebookIntervalResolver.resolve(observedIntervalDays = null, serviceCadenceDays = 42)
        assertEquals(42, r?.days)
        assertEquals(IntervalSource.SERVICE_CADENCE, r?.source)
    }

    @Test
    fun `neither present resolves to null`() {
        assertNull(RebookIntervalResolver.resolve(observedIntervalDays = null, serviceCadenceDays = null))
    }

    @Test
    fun `observed alone is used`() {
        val r = RebookIntervalResolver.resolve(observedIntervalDays = 7, serviceCadenceDays = null)
        assertEquals(7, r?.days)
        assertEquals(IntervalSource.OBSERVED, r?.source)
    }

    @Test
    fun `non-positive observed interval is ignored and falls back to cadence`() {
        val r = RebookIntervalResolver.resolve(observedIntervalDays = 0, serviceCadenceDays = 30)
        assertEquals(30, r?.days)
        assertEquals(IntervalSource.SERVICE_CADENCE, r?.source)
    }

    @Test
    fun `non-positive cadence is ignored`() {
        assertNull(RebookIntervalResolver.resolve(observedIntervalDays = null, serviceCadenceDays = 0))
        assertNull(RebookIntervalResolver.resolve(observedIntervalDays = null, serviceCadenceDays = -5))
    }
}
