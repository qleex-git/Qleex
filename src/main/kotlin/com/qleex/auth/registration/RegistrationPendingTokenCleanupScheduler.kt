package com.qleex.auth.registration

import com.qleex.audit.AuditService
import com.qleex.common.scheduling.FailureMode
import com.qleex.common.scheduling.JobCategory
import com.qleex.common.scheduling.JobConfig
import com.qleex.common.scheduling.ScheduledJobExecutor
import io.micrometer.core.instrument.MeterRegistry
import tools.jackson.databind.ObjectMapper
import org.slf4j.LoggerFactory
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import org.springframework.transaction.annotation.Transactional
import java.time.Clock
import java.time.Duration
import java.time.temporal.ChronoUnit

/**
 * Hourly reaper for `registration_pending_tokens`: hard-deletes rows where
 * `expires_at < now AND consumed_at IS NULL`.
 *
 * Per `feedback_no_gate_retention`: NOT gated behind
 * `app.auth.split-consent.enabled`. Once the flag has been ON and rows
 * exist, they MUST age out even after a flip back to OFF. Lazy purge in
 * [RegistrationPendingTokenService.issue] backstops this scheduler — both
 * layers are needed for resilience against scheduler drift / pod downtime.
 *
 * Cadence: top of every hour at minute 7 (offset from other cleanup
 * schedulers — Postbox webhook dedup runs at minute 5, PendingEmailChange
 * at 04:30 daily). Lock lease 2 minutes — single DELETE on a partial index.
 *
 * Audit row carries `{count, byProvider, oldestAgeHours}` so an operator
 * troubleshooting backlog can see distribution without an extra SQL query.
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
            // Counter even when 0 — operators want non-incrementing rate as a
            // liveness signal (same rationale as PendingEmailChangeCleanupScheduler).
            meterRegistry.counter("auth.registration.pending.expired", "scope", "scheduler").increment(result.deleted.toDouble())
            if (result.deleted > 0) {
                log.info(
                    "RegistrationPendingTokenCleanup: deleted {} expired rows (byProvider={}, oldestAgeHours={})",
                    result.deleted, result.byProvider, result.oldestAgeHours,
                )
            }
        }
    }
}

/**
 * Transactional cleanup wrapper — kept separate from the scheduler per the
 * project convention (schedulers must not depend on repositories directly;
 * see `OtpCodeCleanupService` rationale).
 */
@org.springframework.stereotype.Service
class RegistrationPendingTokenCleanupService(
    private val repository: RegistrationPendingTokenRepository,
    private val auditService: AuditService,
    private val objectMapper: ObjectMapper,
    private val clock: Clock,
) {

    @Transactional
    fun purgeExpired(): CleanupResult {
        val now = java.time.Instant.now(clock)

        // DELETE ... RETURNING in one statement so the byProvider counts +
        // oldest-age in the audit row exactly match the rows actually deleted.
        // Eliminates the TOCTOU window between a pre-aggregate SELECT and the
        // DELETE that previously over-counted rows consumed by concurrent
        // /complete traffic between the two queries.
        val deletedRows = repository.deleteExpiredReturning(now)
        if (deletedRows.isEmpty()) {
            return CleanupResult(deleted = 0, byProvider = emptyMap(), oldestAgeHours = 0)
        }

        val byProvider: Map<String, Long> = deletedRows
            .groupingBy { (it[0] as String) }       // provider column from RETURNING
            .eachCount()
            .mapValues { it.value.toLong() }

        val oldestAgeHours: Long = deletedRows
            .mapNotNull { row ->
                // created_at is timestamptz — JDBC returns java.sql.Timestamp or
                // java.time.OffsetDateTime depending on driver; coerce safely.
                when (val v = row[1]) {
                    is java.sql.Timestamp -> v.toInstant()
                    is java.time.OffsetDateTime -> v.toInstant()
                    is java.time.Instant -> v
                    else -> null
                }
            }
            .minOrNull()
            ?.let { ChronoUnit.HOURS.between(it, now) }
            ?: 0

        val deleted = deletedRows.size

        auditService.log(
            action = AuditActions.REGISTRATION_PENDING_EXPIRED,
            entityType = "AUTH",
            metadata = objectMapper.writeValueAsString(
                mapOf(
                    "count" to deleted,
                    "byProvider" to byProvider,
                    "oldestAgeHours" to oldestAgeHours,
                ),
            ),
        )

        return CleanupResult(deleted = deleted, byProvider = byProvider, oldestAgeHours = oldestAgeHours)
    }

    data class CleanupResult(val deleted: Int, val byProvider: Map<String, Long>, val oldestAgeHours: Long)
}
