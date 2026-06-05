package com.qleex.admin

import com.qleex.audit.AuditRepository
import com.qleex.audit.AuditService
import com.qleex.common.config.AppUrlProperties
import com.qleex.common.scheduling.FailureMode
import com.qleex.common.scheduling.JobCategory
import com.qleex.common.scheduling.JobConfig
import com.qleex.common.scheduling.ScheduledJobExecutor
import com.qleex.notifications.transport.LifecycleEmailService
import com.qleex.users.enums.AuthProvider
import com.qleex.users.enums.Role
import com.qleex.users.enums.UserStatus
import com.qleex.users.repository.UserAuthIdentityRepository
import com.qleex.users.repository.UserRepository
import org.slf4j.LoggerFactory
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.UUID

/**
 * Phase 3b — quarterly access-review re-certification reminder. Daily tick; emails every active
 * SUPER_ADMIN a nudge to review staff access (the access-review endpoint/CSV), at most once per
 * quarter. Idempotency uses the audit log (a `STAFF_ACCESS_RECERT_REMINDER` row within the last
 * ~85 days suppresses re-sending) — no extra table or per-machine state.
 */
@Component
class StaffAccessRecertReminderScheduler(
    private val userRepository: UserRepository,
    private val identityRepository: UserAuthIdentityRepository,
    private val auditRepository: AuditRepository,
    private val lifecycleEmailService: LifecycleEmailService,
    private val auditService: AuditService,
    private val appUrlProperties: AppUrlProperties,
    private val executor: ScheduledJobExecutor,
    private val clock: Clock,
) {
    private val log = LoggerFactory.getLogger(StaffAccessRecertReminderScheduler::class.java)

    @Scheduled(fixedDelay = 86_400_000) // daily
    fun remind() {
        executor.execute(
            JobConfig(
                name = "staff-access-recert-reminder",
                lockLease = Duration.ofMinutes(5),
                jobCategory = JobCategory.RETENTION,
                batchSize = 50,
                failureMode = FailureMode.FAIL_FAST,
            ),
        ) { runReminder() }
    }

    fun runReminder() {
        val now = Instant.now(clock)
        // Quarterly cadence: a reminder in the last ~85 days suppresses this run.
        if (auditRepository.countByActionAndCreatedAtAfter("STAFF_ACCESS_RECERT_REMINDER", now.minus(Duration.ofDays(85))) > 0) {
            return
        }
        val supers = userRepository.findByRoleIn(setOf(Role.SUPER_ADMIN)).filter { it.status == UserStatus.ACTIVE }
        if (supers.isEmpty()) return

        var sent = 0
        supers.forEach { sa ->
            val email = emailOf(requireNotNull(sa.id)) ?: return@forEach
            runCatching {
                lifecycleEmailService.sendSecurityIncident(
                    to = email, locale = sa.preferredLanguage.toLocale(),
                    incidentType = "Ежеквартальная сверка доступа сотрудников — проверьте список staff (access-review)",
                    severity = "INFO", detectedAt = now, ctaUrl = appUrlProperties.adminUrl("/access-review"),
                )
                sent++
            }.onFailure { log.warn("recert reminder failed for superadmin={}: {}", sa.id, it.message) }
        }
        auditService.log(
            action = "STAFF_ACCESS_RECERT_REMINDER", actorId = null, entityType = "AUTH",
            metadata = """{"superAdmins":${supers.size},"sent":$sent}""",
        )
    }

    private fun emailOf(userId: UUID): String? =
        identityRepository.findAllByUserId(userId)
            .firstOrNull { it.provider == AuthProvider.EMAIL && it.verified }
            ?.providerUserId
}
