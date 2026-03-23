package com.qleex.common.scheduling

import com.qleex.common.lock.SchedulerLockService
import io.micrometer.core.instrument.MeterRegistry
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Component
import java.time.Duration

data class JobConfig(
    val name: String,
    val lockKey: String = name,
    val lockLease: Duration = Duration.ofMinutes(5),
    val batchSize: Int = Int.MAX_VALUE,
    val singleton: Boolean = true,
)

sealed class JobResult<out T> {
    data class Completed<T>(val value: T, val durationMs: Long) : JobResult<T>()
    data class Skipped(val reason: String) : JobResult<Nothing>()
    data class Failed(val error: Throwable) : JobResult<Nothing>()
}

@Component
class ScheduledJobExecutor(
    private val lockService: SchedulerLockService,
    private val meterRegistry: MeterRegistry,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    fun <T> execute(config: JobConfig, work: () -> T): JobResult<T> {
        if (!config.singleton) {
            return runJob(config, work)
        }

        val result = lockService.withLock(config.lockKey, config.lockLease) {
            runJob(config, work)
        }

        return result ?: run {
            meterRegistry.counter("job.skipped", "job", config.name).increment()
            log.debug("Job {} skipped: lock held by another instance", config.name)
            JobResult.Skipped("lock_held")
        }
    }

    private fun <T> runJob(config: JobConfig, work: () -> T): JobResult<T> {
        val start = System.currentTimeMillis()
        meterRegistry.counter("job.started", "job", config.name).increment()

        return try {
            val result = work()
            val elapsed = System.currentTimeMillis() - start
            meterRegistry.counter("job.completed", "job", config.name).increment()
            meterRegistry.timer("job.duration", "job", config.name).record(Duration.ofMillis(elapsed))
            log.debug("Job {} completed in {}ms", config.name, elapsed)
            JobResult.Completed(result, elapsed)
        } catch (e: Throwable) {
            val elapsed = System.currentTimeMillis() - start
            meterRegistry.counter("job.failed", "job", config.name).increment()
            log.error("Job {} failed after {}ms: {}", config.name, elapsed, e.message, e)
            JobResult.Failed(e)
        }
    }
}
