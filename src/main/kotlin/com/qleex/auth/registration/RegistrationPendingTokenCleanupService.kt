package com.qleex.auth.registration

import com.qleex.audit.AuditService
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import tools.jackson.databind.ObjectMapper
import java.time.Clock
import java.time.temporal.ChronoUnit

/**
 * Transactional cleanup wrapper for [RegistrationPendingToken] — separated
 * from [RegistrationPendingTokenCleanupScheduler] per the project convention:
 * schedulers must not depend on repositories directly so that the
 * `@Scheduled` bean stays thin (no transaction propagation hazards) and the
 * transactional unit is independently testable.
 *
 * See `OtpCodeCleanupService` for the same pattern.
 */
@Service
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
