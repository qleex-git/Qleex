package com.qleex.common.scheduling

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class SchedulerRegistryTest {

    private val registry = SchedulerRegistry()
    private val cfg = JobConfig(name = "test-job", jobCategory = JobCategory.RETENTION)

    @Test
    fun `empty registry returns empty snapshot`() {
        assertTrue(registry.snapshot().isEmpty())
        assertNull(registry.get("anything"))
    }

    @Test
    fun `Completed records duration + outcome and clears error fields`() {
        registry.recordExecution(cfg, JobResult.Completed("ok", durationMs = 42))

        val s = registry.get("test-job")!!
        assertEquals("Completed", s.lastOutcome)
        assertEquals(42L, s.lastDurationMs)
        assertEquals(1, s.runCount)
        assertEquals(1, s.completedCount)
        assertEquals(0, s.failedCount)
        assertNull(s.lastErrorClass)
        assertNotNull(s.lastRunAt)
    }

    @Test
    fun `Failed captures exception class + truncated message`() {
        val longMessage = "x".repeat(1000)
        registry.recordExecution(cfg, JobResult.Failed(IllegalStateException(longMessage)))

        val s = registry.get("test-job")!!
        assertEquals("Failed", s.lastOutcome)
        assertEquals("IllegalStateException", s.lastErrorClass)
        assertEquals(500, s.lastErrorMessage!!.length) // capped
        assertEquals(1, s.failedCount)
        assertNull(s.lastDurationMs)
    }

    @Test
    fun `Skipped records reason without touching error fields`() {
        registry.recordExecution(cfg, JobResult.Skipped("lock_held"))

        val s = registry.get("test-job")!!
        assertEquals("Skipped", s.lastOutcome)
        assertEquals("lock_held", s.lastSkipReason)
        assertEquals(1, s.skippedCount)
        assertNull(s.lastErrorClass)
    }

    @Test
    fun `subsequent runs accumulate counters and overwrite last-snapshot fields`() {
        registry.recordExecution(cfg, JobResult.Completed(Unit, 10))
        registry.recordExecution(cfg, JobResult.Failed(RuntimeException("boom")))
        registry.recordExecution(cfg, JobResult.Completed(Unit, 20))

        val s = registry.get("test-job")!!
        assertEquals(3, s.runCount)
        assertEquals(2, s.completedCount)
        assertEquals(1, s.failedCount)
        // Last snapshot is the most recent Completed → error fields cleared
        assertEquals("Completed", s.lastOutcome)
        assertEquals(20L, s.lastDurationMs)
        assertNull(s.lastErrorClass)
    }

    @Test
    fun `snapshot is sorted by name and returns immutable copies`() {
        registry.recordExecution(JobConfig(name = "z-job"), JobResult.Completed(Unit, 1))
        registry.recordExecution(JobConfig(name = "a-job"), JobResult.Completed(Unit, 1))
        registry.recordExecution(JobConfig(name = "m-job"), JobResult.Completed(Unit, 1))

        val names = registry.snapshot().map { it.name }
        assertEquals(listOf("a-job", "m-job", "z-job"), names)
    }
}
