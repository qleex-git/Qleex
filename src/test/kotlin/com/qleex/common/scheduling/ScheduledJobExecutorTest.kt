package com.qleex.common.scheduling

import com.qleex.common.lock.SchedulerLockService
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.kotlin.any
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import java.time.Duration

@ExtendWith(MockitoExtension::class)
class ScheduledJobExecutorTest {

    @Mock
    private lateinit var lockService: SchedulerLockService

    private lateinit var meterRegistry: SimpleMeterRegistry
    private lateinit var executor: ScheduledJobExecutor

    @BeforeEach
    fun setUp() {
        meterRegistry = SimpleMeterRegistry()
        executor = ScheduledJobExecutor(lockService, meterRegistry, SchedulerRegistry())
    }

    // --- Singleton lock behavior ---

    @Test
    fun `singleton job acquires lock and runs work`() {
        whenever(lockService.withLock<JobResult<String>>(any(), any(), any())).thenAnswer {
            @Suppress("UNCHECKED_CAST")
            val block = it.arguments[2] as () -> JobResult<String>
            block()
        }

        val config = JobConfig(name = "test-job")
        val result = executor.execute(config) { "done" }

        assertInstanceOf(JobResult.Completed::class.java, result)
        assertEquals("done", (result as JobResult.Completed).value)
    }

    @Test
    fun `singleton job skips when lock held`() {
        whenever(lockService.withLock<JobResult<Unit>>(any(), any(), any())).thenReturn(null)

        val config = JobConfig(name = "test-job")
        val result = executor.execute(config) { }

        assertInstanceOf(JobResult.Skipped::class.java, result)
        assertEquals("lock_held", (result as JobResult.Skipped).reason)
    }

    @Test
    fun `non-singleton job runs without lock`() {
        val config = JobConfig(name = "test-job", singleton = false)
        val result = executor.execute(config) { "no-lock" }

        assertInstanceOf(JobResult.Completed::class.java, result)
        assertEquals("no-lock", (result as JobResult.Completed).value)
        verify(lockService, never()).withLock<Any>(any(), any(), any())
    }

    // --- Failure handling ---

    @Test
    fun `failed work returns Failed result`() {
        val config = JobConfig(name = "test-job", singleton = false)
        val result = executor.execute<String>(config) { throw RuntimeException("boom") }

        assertInstanceOf(JobResult.Failed::class.java, result)
        assertEquals("boom", (result as JobResult.Failed).error.message)
    }

    // --- Metrics ---

    @Test
    fun `metrics recorded on completion`() {
        val config = JobConfig(name = "test-job", singleton = false)
        executor.execute(config) { "ok" }

        assertEquals(1.0, meterRegistry.counter("job.started", "job", "test-job", "category", "GENERAL").count())
        assertEquals(1.0, meterRegistry.counter("job.completed", "job", "test-job", "category", "GENERAL").count())
        assertTrue(meterRegistry.timer("job.duration", "job", "test-job", "category", "GENERAL").count() > 0)
    }

    @Test
    fun `metrics recorded on skip`() {
        whenever(lockService.withLock<JobResult<Unit>>(any(), any(), any())).thenReturn(null)

        val config = JobConfig(name = "skip-job")
        executor.execute(config) { }

        assertEquals(1.0, meterRegistry.counter("job.skipped", "job", "skip-job", "category", "GENERAL").count())
    }

    @Test
    fun `metrics recorded on failure`() {
        val config = JobConfig(name = "fail-job", singleton = false)
        executor.execute<Unit>(config) { throw RuntimeException("fail") }

        assertEquals(1.0, meterRegistry.counter("job.started", "job", "fail-job", "category", "GENERAL").count())
        assertEquals(1.0, meterRegistry.counter("job.failed", "job", "fail-job", "category", "GENERAL").count())
    }

    @Test
    fun `metrics tagged with jobCategory`() {
        val config = JobConfig(name = "payment-job", singleton = false, jobCategory = JobCategory.PAYMENT)
        executor.execute(config) { "ok" }

        assertEquals(1.0, meterRegistry.counter("job.started", "job", "payment-job", "category", "PAYMENT").count())
        assertEquals(1.0, meterRegistry.counter("job.completed", "job", "payment-job", "category", "PAYMENT").count())
    }

    // --- Overrun warnings (observability) ---

    @Test
    fun `maxRunDuration exceeded does not fail job`() {
        val config = JobConfig(
            name = "slow-job",
            singleton = false,
            maxRunDuration = Duration.ofMillis(1),
        )
        val result = executor.execute(config) {
            Thread.sleep(50)
            "slow-done"
        }

        assertInstanceOf(JobResult.Completed::class.java, result)
        assertEquals("slow-done", (result as JobResult.Completed).value)
    }

    @Test
    fun `lease overrun does not fail singleton job`() {
        whenever(lockService.withLock<JobResult<String>>(any(), any(), any())).thenAnswer {
            @Suppress("UNCHECKED_CAST")
            val block = it.arguments[2] as () -> JobResult<String>
            block()
        }

        val config = JobConfig(
            name = "overrun-job",
            lockLease = Duration.ofMillis(1),
            maxRunDuration = Duration.ofMinutes(5),
        )
        val result = executor.execute(config) {
            Thread.sleep(50)
            "overrun-done"
        }

        assertInstanceOf(JobResult.Completed::class.java, result)
        assertEquals("overrun-done", (result as JobResult.Completed).value)
    }

    @Test
    fun `lease overrun check skipped for non-singleton`() {
        val config = JobConfig(
            name = "non-singleton-overrun",
            singleton = false,
            lockLease = Duration.ofMillis(1),
            maxRunDuration = Duration.ofMinutes(5),
        )

        // Should not warn about lease overrun since singleton=false
        val result = executor.execute(config) {
            Thread.sleep(50)
            "ok"
        }

        assertInstanceOf(JobResult.Completed::class.java, result)
    }

    // --- Config defaults ---

    @Test
    fun `default config values applied correctly`() {
        val config = JobConfig(name = "defaults-test")

        assertEquals("defaults-test", config.lockKey)
        assertEquals(Duration.ofMinutes(5), config.lockLease)
        assertTrue(config.singleton)
        assertEquals(Int.MAX_VALUE, config.batchSize)
        assertEquals(JobCategory.GENERAL, config.jobCategory)
        assertEquals(FailureMode.FAIL_FAST, config.failureMode)
        assertEquals(Duration.ofMinutes(5), config.maxRunDuration)
    }
}
