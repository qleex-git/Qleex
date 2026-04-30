package com.qleex.common.scheduling

import org.springframework.stereotype.Component
import java.time.Instant
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/**
 * Live in-memory registry of every job that has flown through
 * [ScheduledJobExecutor]. Powers the `/actuator/schedulers` endpoint
 * so on-call can answer "did the daily summary scheduler fire today?
 * how long did it take? did it lock-skip?" without grep'ing pod logs.
 *
 * Entries are added lazily on first execution — a scheduler that
 * hasn't fired yet doesn't appear. A pod restart wipes the registry;
 * that's intentional, the gauges and metrics are the long-lived
 * source of truth, this is the freshest-snapshot view.
 *
 * Thread-safe via ConcurrentHashMap + AtomicLong counters; no global
 * lock. Each scheduler's status is independent.
 */
@Component
class SchedulerRegistry {

    private val statuses = ConcurrentHashMap<String, MutableJobStatus>()

    fun recordExecution(config: JobConfig, result: JobResult<*>) {
        val status = statuses.computeIfAbsent(config.name) { MutableJobStatus(config) }
        status.update(result)
    }

    /** Snapshot copy — caller mutation cannot leak back into registry. */
    fun snapshot(): List<JobStatus> = statuses.values
        .map { it.toImmutable() }
        .sortedBy { it.name }

    /** Lookup one job by name. Returns null if it never executed. */
    fun get(name: String): JobStatus? = statuses[name]?.toImmutable()
}

/** Public read-only snapshot. */
data class JobStatus(
    val name: String,
    val category: JobCategory,
    val singleton: Boolean,
    val lockKey: String,
    val runCount: Long,
    val completedCount: Long,
    val failedCount: Long,
    val skippedCount: Long,
    val lastRunAt: Instant?,
    val lastDurationMs: Long?,
    val lastOutcome: String?,         // "Completed" | "Failed" | "Skipped"
    val lastErrorClass: String?,      // null unless lastOutcome == "Failed"
    val lastErrorMessage: String?,    // null unless lastOutcome == "Failed"
    val lastSkipReason: String?,      // null unless lastOutcome == "Skipped"
)

/** Mutable backing store. Updates are intra-job-serial via single-writer convention
 *  (each scheduler runs single-threaded under its own lock); cross-job concurrency
 *  is fine because each entry has its own counters. */
private class MutableJobStatus(private val config: JobConfig) {
    private val runCount       = AtomicLong(0)
    private val completedCount = AtomicLong(0)
    private val failedCount    = AtomicLong(0)
    private val skippedCount   = AtomicLong(0)

    @Volatile private var lastRunAt: Instant? = null
    @Volatile private var lastDurationMs: Long? = null
    @Volatile private var lastOutcome: String? = null
    @Volatile private var lastErrorClass: String? = null
    @Volatile private var lastErrorMessage: String? = null
    @Volatile private var lastSkipReason: String? = null

    fun update(result: JobResult<*>) {
        runCount.incrementAndGet()
        lastRunAt = Instant.now()

        when (result) {
            is JobResult.Completed<*> -> {
                completedCount.incrementAndGet()
                lastDurationMs = result.durationMs
                lastOutcome = "Completed"
                lastErrorClass = null
                lastErrorMessage = null
                lastSkipReason = null
            }
            is JobResult.Failed -> {
                failedCount.incrementAndGet()
                lastDurationMs = null
                lastOutcome = "Failed"
                lastErrorClass = result.error.javaClass.simpleName
                // Cap message at 500 chars — Actuator endpoint returns JSON; an
                // unbounded stack trace kills the response payload.
                lastErrorMessage = result.error.message?.take(500)
                lastSkipReason = null
            }
            is JobResult.Skipped -> {
                skippedCount.incrementAndGet()
                lastDurationMs = null
                lastOutcome = "Skipped"
                lastErrorClass = null
                lastErrorMessage = null
                lastSkipReason = result.reason
            }
        }
    }

    fun toImmutable() = JobStatus(
        name = config.name,
        category = config.jobCategory,
        singleton = config.singleton,
        lockKey = config.lockKey,
        runCount = runCount.get(),
        completedCount = completedCount.get(),
        failedCount = failedCount.get(),
        skippedCount = skippedCount.get(),
        lastRunAt = lastRunAt,
        lastDurationMs = lastDurationMs,
        lastOutcome = lastOutcome,
        lastErrorClass = lastErrorClass,
        lastErrorMessage = lastErrorMessage,
        lastSkipReason = lastSkipReason,
    )
}
