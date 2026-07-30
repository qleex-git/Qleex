package com.qleex.auth.registration

import com.qleex.common.scheduling.FailureMode
import com.qleex.common.scheduling.JobCategory
import com.qleex.common.scheduling.JobConfig
import com.qleex.common.scheduling.ScheduledJobExecutor
import io.micrometer.core.instrument.MeterRegistry
import org.slf4j.LoggerFactory
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import java.time.Duration

/**
 * Hourly reaper for `registration_pending_tokens`: hard-deletes rows where
 * `expires_at < now AND consumed_at IS NULL`.
 *
 * Per `feedback_no_gate_retention`: the scheduler runs unconditionally so
 * rows are aged out even if the producer paths are later disabled. Lazy
 * purge in [RegistrationPendingTokenService.issue] backstops this scheduler
 * — both layers are needed for resilience against scheduler drift / pod
 * downtime.
 *
 * Cadence: top of every hour at minute 7 (offset from other cleanup
 * schedulers — Postbox webhook dedup runs at minute 5, PendingEmailChange
 * at 04:30 daily). Lock lease 2 minutes — single DELETE on a partial index.
 *
 * Audit row carries `{count, byProvider, oldestAgeHours}` so an operator
 * troubleshooting backlog can see distribution without an extra SQL query.
 * See [RegistrationPendingTokenCleanupService.purgeExpired] for the
 * transactional work.
 */
@Component
class RegistrationPendingTokenCleanupScheduler(
    private val executor: ScheduledJobExecutor,
    private val service: RegistrationPendingTokenCleanupService,
    private val meterRegistry: MeterRegistry,
) {
    private val log = LoggerFactory.getLogger(RegistrationPendingTokenCleanupScheduler::class.java)

    @Scheduled(cron = "0 7 * * * *")
    fun run() {
        executor.execute(
            JobConfig(
                name = "registration-pending-cleanup",
                lockLease = Duration.ofMinutes(2),
                jobCategory = JobCategory.RETENTION,
                batchSize = 1000,
                failureMode = FailureMode.FAIL_FAST,
            ),
        ) {
            val result = service.purgeExpired()
            // ЖИВОСТЬ и РАБОТА — разные счётчики (аудит прода 2026-07-30).
            //
            // Здесь стоял один счётчик с комментарием «инкрементим даже на 0, чтобы
            // нулевой rate служил сигналом живости». Это не работает: increment(0.0)
            // не меняет значение счётчика, поэтому rate == 0 одинаково означает и
            // «планировщик умер», и «удалять было нечего». На проде с тремя
            // пользователями второе — норма, и алерт RegistrationPendingCleanupStuck
            // горел постоянно, обесценивая себя.
            //
            // Теперь: `runs` растёт на 1 за каждый прогон (живость),
            // `expired` — на число удалённых строк (объём работы).
            meterRegistry.counter("auth.registration.pending.cleanup.runs").increment()
            meterRegistry.counter("auth.registration.pending.expired", "scope", "scheduler")
                .increment(result.deleted.toDouble())
            if (result.deleted > 0) {
                log.info(
                    "RegistrationPendingTokenCleanup: deleted {} expired rows (byProvider={}, oldestAgeHours={})",
                    result.deleted, result.byProvider, result.oldestAgeHours,
                )
            }
        }
    }
}
