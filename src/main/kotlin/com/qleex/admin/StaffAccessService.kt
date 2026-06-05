package com.qleex.admin

import com.qleex.audit.AdminAuditService
import com.qleex.audit.AuditService
import com.qleex.auth.StaffAuthProperties
import com.qleex.common.config.AppUrlProperties
import com.qleex.common.exception.BusinessRuleException
import com.qleex.common.exception.NotFoundException
import com.qleex.notifications.transport.LifecycleEmailService
import com.qleex.users.entity.User
import com.qleex.users.enums.AuthProvider
import com.qleex.users.enums.Role
import com.qleex.users.repository.RefreshTokenRepository
import com.qleex.users.repository.UserAuthIdentityRepository
import com.qleex.users.repository.UserRepository
import jakarta.servlet.http.HttpServletRequest
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.UUID

/**
 * Phase 3b — time-bound staff roles + access review.
 *
 * [setRoleExpiry] assigns/clears an optional expiry on a staff grant (never SUPER_ADMIN).
 * [runExpirySweep] (scheduled, runs regardless of any flag): downgrades expired staff to CLIENT,
 * revokes their sessions, audits + notifies; and warns staff whose access expires soon (once).
 * [accessReview] lists active staff for periodic re-certification.
 */
@Service
class StaffAccessService(
    private val userRepository: UserRepository,
    private val refreshTokenRepository: RefreshTokenRepository,
    private val identityRepository: UserAuthIdentityRepository,
    private val auditRepository: com.qleex.audit.AuditRepository,
    private val adminAuditService: AdminAuditService,
    private val auditService: AuditService,
    private val lifecycleEmailService: LifecycleEmailService,
    private val appUrlProperties: AppUrlProperties,
    private val staffAuthProperties: StaffAuthProperties,
    private val clock: Clock,
) {
    private val log = LoggerFactory.getLogger(StaffAccessService::class.java)

    @Transactional
    fun setRoleExpiry(actor: User, targetId: UUID, expiresAt: Instant?, reason: String, request: HttpServletRequest) {
        val target = userRepository.findById(targetId).orElseThrow { NotFoundException("Пользователь не найден") }
        if (!target.role.isStaff) throw BusinessRuleException("Срок действия роли можно задать только сотруднику")
        if (target.role == Role.SUPER_ADMIN) throw BusinessRuleException("Нельзя задавать срок действия для SUPER_ADMIN")
        if (expiresAt != null && !expiresAt.isAfter(Instant.now(clock))) {
            throw BusinessRuleException("Дата истечения должна быть в будущем")
        }
        userRepository.setRoleExpiry(targetId, expiresAt)
        adminAuditService.logDangerousAction(
            action = "STAFF_ROLE_EXPIRY_SET", actor = actor, request = request,
            entityType = "USER", entityId = targetId.toString(), reason = reason,
            newValue = expiresAt?.toString() ?: "cleared",
        )
    }

    fun accessReview(): List<StaffAccessReviewDto> =
        userRepository.findByRoleIn(Role.STAFF_ROLES)
            .sortedByDescending { it.createdAt }
            .map { u ->
                val id = requireNotNull(u.id)
                // Who last granted/changed this user's role + when (best-effort from the audit log).
                val grant = auditRepository.findFirstByEntityIdAndActionInOrderByCreatedAtDesc(
                    id.toString(), GRANT_ACTIONS,
                )
                StaffAccessReviewDto(
                    id = id,
                    name = u.name,
                    email = emailOf(id),
                    role = u.role.name,
                    status = u.status.name,
                    grantedByEmail = grant?.actorId?.let { emailOf(it) },
                    grantedAt = grant?.createdAt,
                    lastLoginAt = refreshTokenRepository.findLastUsedAtByUserId(id),
                    roleExpiresAt = u.roleExpiresAt,
                    createdAt = u.createdAt,
                )
            }

    /** Scheduled sweep. Returns the number of roles downgraded. Idempotent; safe to re-run. */
    @Transactional
    fun runExpirySweep(): Int {
        val now = Instant.now(clock)
        val expired = userRepository.findExpiredStaffRoles(now)
        expired.forEach { u ->
            val id = requireNotNull(u.id)
            val oldRole = u.role.name
            val email = emailOf(id)
            val locale = u.preferredLanguage.toLocale()
            userRepository.expireStaffRole(id) // role → CLIENT + clears expiry markers (atomic)
            refreshTokenRepository.deleteAllByUserId(id)
            auditService.log(
                action = "STAFF_ROLE_EXPIRED", actorId = null, entityType = "USER", entityId = id.toString(),
                metadata = """{"oldRole":"$oldRole"}""",
            )
            if (email != null) {
                runCatching {
                    lifecycleEmailService.sendSecurityIncident(
                        to = email, locale = locale,
                        incidentType = "Срок доступа сотрудника истёк — роль понижена до CLIENT",
                        severity = "WARNING", detectedAt = now, ctaUrl = appUrlProperties.adminUrl("/"),
                    )
                }.onFailure { log.warn("role-expired notice failed for user={}: {}", id, it.message) }
            }
        }

        // Two-stage "expiring soon" warnings (default 7d then 1d). Thresholds are evaluated
        // descending; each row's role_expiry_warn_stage records how many stages already fired, so
        // a stage sends at most once and a re-grant (which resets the stage) re-warns.
        val thresholds = staffAuthProperties.roleExpiryWarnDays.sortedDescending() // e.g. [7, 1]
        val maxWindow = thresholds.firstOrNull() ?: 7L
        val candidates = userRepository.findStaffWithUpcomingExpiry(now, now.plus(Duration.ofDays(maxWindow)))
        candidates.forEach { u ->
            val id = requireNotNull(u.id)
            val expiresAt = u.roleExpiresAt ?: return@forEach
            // Highest stage whose threshold has been crossed (stage 1 = widest window, stage N = nearest).
            var dueStage = 0
            thresholds.forEachIndexed { i, d -> if (!expiresAt.isAfter(now.plus(Duration.ofDays(d)))) dueStage = i + 1 }
            if (dueStage <= u.roleExpiryWarnStage) return@forEach
            userRepository.setRoleExpiryWarnStage(id, dueStage, now)
            val email = emailOf(id)
            if (email != null) {
                val daysLeft = Duration.between(now, expiresAt).toDays().coerceAtLeast(0)
                runCatching {
                    lifecycleEmailService.sendSecurityIncident(
                        to = email, locale = u.preferredLanguage.toLocale(),
                        incidentType = "Срок вашего доступа сотрудника истекает через ~$daysLeft дн.",
                        severity = "INFO", detectedAt = expiresAt, ctaUrl = appUrlProperties.adminUrl("/"),
                    )
                }.onFailure { log.warn("role-expiring warning failed for user={}: {}", id, it.message) }
            }
        }
        return expired.size
    }

    private fun emailOf(userId: UUID): String? =
        identityRepository.findAllByUserId(userId)
            .firstOrNull { it.provider == AuthProvider.EMAIL && it.verified }
            ?.providerUserId

    private companion object {
        // Actions that represent "this user's role was granted/changed" — newest wins for granted-by.
        val GRANT_ACTIONS = setOf("CHANGE_USER_ROLE", "ROLE_GRANT_APPROVED", "STAFF_INVITE_CONFIRMED")
    }
}

/** One staff access-review row for periodic re-certification (SUPER_ADMIN). */
data class StaffAccessReviewDto(
    val id: UUID,
    val name: String?,
    val email: String?,
    val role: String,
    val status: String,
    val grantedByEmail: String?,
    val grantedAt: Instant?,
    val lastLoginAt: Instant?,
    val roleExpiresAt: Instant?,
    val createdAt: Instant,
)
