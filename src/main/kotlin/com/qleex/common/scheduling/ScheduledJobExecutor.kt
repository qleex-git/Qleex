package com.qleex.common.scheduling

import com.qleex.common.lock.SchedulerLockService
import io.micrometer.core.instrument.MeterRegistry
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Component
import java.time.Duration

/**
 * Scheduler execution primitive — centralizes lock acquisition, metrics, and observability
 * for all scheduled jobs. Replaces ad-hoc [SchedulerLockService.withLock] calls.
 *
 * Three-layer contract:
 * 1. **Runtime-enforced**: singleton lock, result types, metrics, overrun warnings
 * 2. **Declarative metadata**: [JobCategory], [FailureMode], batchSize — not enforced by executor,
 *    used as source of truth for [docs/SCHEDULER_CONTRACTS.md] and migration batches (B2.1–B2.4)
 * 3. **Future hooks**: per-item continue semantics, lease renewal — deferred
 *
 * Config notes:
 * - If [JobConfig.singleton] = false, [JobConfig.lockKey] and [JobConfig.lockLease] are ignored
 * - [JobConfig.maxRunDuration] should be ≤ [JobConfig.lockLease] for singleton jobs
 * - Two concurrent calls with same lockKey but different config is a caller bug
 */
@Component
class ScheduledJobExecutor(
    private val lockService: SchedulerLockService,
    private val meterRegistry: MeterRegistry,
    private val registry: SchedulerRegistry,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    fun <T> execute(config: JobConfig, work: () -> T): JobResult<T> {
        val result: JobResult<T> = if (!config.singleton) {
            runJob(config, work)
        } else {
            lockService.withLock(config.lockKey, config.lockLease) {
                runJob(config, work)
            } ?: run {
                meterRegistry.counter(
                    "job.skipped",
                    "job", config.name, "category", config.jobCategory.name,
                ).increment()
                log.debug("Job {} skipped: lock held by another instance", config.name)
                JobResult.Skipped("lock_held")
            }
        }

        // Hook into SchedulerRegistry — every execution (including
        // lock-skipped ones) lands in the in-memory snapshot exposed
        // via /actuator/schedulers.
        registry.recordExecution(config, result)
        return result
    }

    private fun <T> runJob(config: JobConfig, work: () -> T): JobResult<T> {
        val start = System.currentTimeMillis()
        val tags = arrayOf("job", config.name, "category", config.jobCategory.name)
        meterRegistry.counter("job.started", *tags).increment()

        return try {
            val result = work()
            val elapsed = System.currentTimeMillis() - start

            meterRegistry.counter("job.completed", *tags).increment()
            meterRegistry.timer("job.duration", *tags).record(Duration.ofMillis(elapsed))

            checkOverruns(config, elapsed)

            log.debug("Job {} completed in {}ms", config.name, elapsed)
            JobResult.Completed(result, elapsed)
        } catch (e: Throwable) {
            val elapsed = System.currentTimeMillis() - start
            meterRegistry.counter("job.failed", *tags).increment()
            log.error("Job {} failed after {}ms: {}", config.name, elapsed, e.message, e)
            JobResult.Failed(e)
        }
    }

    private fun checkOverruns(config: JobConfig, elapsedMs: Long) {
        val maxRunMs = config.maxRunDuration.toMillis()
        if (elapsedMs > maxRunMs) {
            log.warn(
                "Job {} overran maxRunDuration ({}ms > {}ms)",
                config.name, elapsedMs, maxRunMs,
            )
        }

        if (config.singleton) {
            val leaseMs = config.lockLease.toMillis()
            if (elapsedMs > leaseMs) {
                log.warn(
                    "Job {} execution ({}ms) exceeded lock lease ({}ms) — potential double-processing risk",
                    config.name, elapsedMs, leaseMs,
                )
            }
        }
    }
}

/**
 * Configuration for a scheduled job.
 *
 * Runtime-enforced fields: [name], [lockKey], [lockLease], [singleton], [maxRunDuration].
 * Declarative metadata: [batchSize], [jobCategory], [failureMode] — used by SCHEDULER_CONTRACTS.md,
 * enforced at scheduler level during migration (B2.1–B2.4).
 */
data class JobConfig(
    val name: String,
    val lockKey: String = name,
    val lockLease: Duration = Duration.ofMinutes(5),
    val singleton: Boolean = true,
    val maxRunDuration: Duration = Duration.ofMinutes(5),
    val batchSize: Int = Int.MAX_VALUE,
    val jobCategory: JobCategory = JobCategory.GENERAL,
    val failureMode: FailureMode = FailureMode.FAIL_FAST,
)

sealed class JobResult<out T> {
    data class Completed<T>(val value: T, val durationMs: Long) : JobResult<T>()
    data class Skipped(val reason: String) : JobResult<Nothing>()
    data class Failed(val error: Throwable) : JobResult<Nothing>()
}

/** Job category for metric tagging and contract classification. */
enum class JobCategory {
    NOTIFICATION,
    RETENTION,
    PAYMENT,
    LIFECYCLE,
    ANALYTICS,
    GENERAL,
}

/**
 * Declarative failure mode — not enforced by [ScheduledJobExecutor].
 * Documents the expected behavior when individual items in a batch fail.
 * Enforcement is at scheduler level during migration.
 */
enum class FailureMode {
    /** Any exception aborts the entire batch. */
    FAIL_FAST,

    /** Log per-item failure, continue processing remaining items. */
    CONTINUE_PER_ITEM,
}
