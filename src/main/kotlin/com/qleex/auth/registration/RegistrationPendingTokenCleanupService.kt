package com.qleex.auth.registration

import com.qleex.audit.AuditService
import org.springframework.beans.factory.annotation.Value
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import tools.jackson.databind.ObjectMapper
import java.time.Clock
import java.time.Duration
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
    // 152-ФЗ ст.21 retention. Default 24h so a support ticket about a botched
    // signup can still resolve "did the user actually request OTP" within
    // business hours. Operator can extend up to ~72h via env var if
    // forensic windows need to widen; longer than that conflicts with the
    // minimisation principle that justifies persisting provider_user_id
    // without explicit consent (152-ФЗ ст.6 ч.1 п.5 → ст.9 deferred).
    @Value("\${app.auth.registration-pending.consumed-retention-hours:24}")
    private val consumedRetentionHours: Long = 24,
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

        // 152-ФЗ ст.21 — also drop CONSUMED rows past the retention window.
        // Originally consumed rows were never purged; every successful signup
        // and every "user reloaded tab" invalidation left a row with the
        // normalised phone/email forever. Audit-events keeps the masked
        // forensic record; the raw provider_user_id here must age out.
        val consumedDeleted = repository.deleteConsumedBefore(
            now.minus(Duration.ofHours(consumedRetentionHours)),
        )

        if (deletedRows.isEmpty() && consumedDeleted == 0) {
            return CleanupResult(deleted = 0, byProvider = emptyMap(), oldestAgeHours = 0, consumedDeleted = 0)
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
                    "consumedDeleted" to consumedDeleted,
                    "consumedRetentionHours" to consumedRetentionHours,
                ),
            ),
        )

        return CleanupResult(
            deleted = deleted,
            byProvider = byProvider,
            oldestAgeHours = oldestAgeHours,
            consumedDeleted = consumedDeleted,
        )
    }

    data class CleanupResult(
        val deleted: Int,
        val byProvider: Map<String, Long>,
        val oldestAgeHours: Long,
        val consumedDeleted: Int = 0,
    )
}
