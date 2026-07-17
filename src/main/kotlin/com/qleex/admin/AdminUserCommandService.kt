package com.qleex.admin

import com.qleex.admin.dto.AdminUserDto
import com.qleex.admin.dto.ChangeFeePromotionDto
import com.qleex.admin.dto.ChangePlatformFeeDto
import com.qleex.admin.dto.ChangeRoleDto
import com.qleex.admin.dto.ChangeStatusDto
import com.qleex.audit.AdminAuditService
import com.qleex.common.exception.BusinessRuleException
import com.qleex.common.exception.NotFoundException
import com.qleex.masters.repository.MasterProfileRepository
import com.qleex.notifications.transport.LifecycleEmailService
import com.qleex.users.entity.User
import com.qleex.users.enums.AuthProvider
import com.qleex.users.enums.Role
import com.qleex.users.repository.RefreshTokenRepository
import com.qleex.users.repository.UserAuthIdentityRepository
import com.qleex.users.repository.UserRepository
import jakarta.servlet.http.HttpServletRequest
import org.slf4j.LoggerFactory
import org.springframework.cache.annotation.CacheEvict
import org.springframework.cache.annotation.Caching
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.math.BigDecimal
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.UUID

@Service
class AdminUserCommandService(
    private val userRepository: UserRepository,
    private val identityRepository: UserAuthIdentityRepository,
    private val refreshTokenRepository: RefreshTokenRepository,
    private val masterRepository: MasterProfileRepository,
    private val adminAuditService: AdminAuditService,
    private val lifecycleEmailService: LifecycleEmailService,
    private val notificationService: com.qleex.bot.NotificationService,
    private val staffRoleGrantRequestRepository: StaffRoleGrantRequestRepository,
    private val staffAuthProperties: com.qleex.auth.StaffAuthProperties,
    private val restrictionService: com.qleex.trust.RestrictionService,
    private val appUrlProperties: com.qleex.common.config.AppUrlProperties,
    private val clock: Clock,
) {
    private val log = LoggerFactory.getLogger(AdminUserCommandService::class.java)

    @Transactional
    fun changeRole(id: UUID, dto: ChangeRoleDto, actor: User, request: HttpServletRequest): RoleChangeResult {
        val target = userRepository.findById(id).orElseThrow { NotFoundException("Пользователь не найден") }
        val reason = validateReason(dto.reason)

        // Invariant 1: Cannot change own role
        if (target.id == actor.id) throw BusinessRuleException("Невозможно изменить собственную роль")
        // Invariant 2: Only SUPER_ADMIN can modify another SUPER_ADMIN
        if (target.role == Role.SUPER_ADMIN && actor.role != Role.SUPER_ADMIN)
            throw BusinessRuleException("Только SUPER_ADMIN может изменить другого SUPER_ADMIN")
        // Invariant 3: Only SUPER_ADMIN can grant staff roles
        if (dto.role.isStaff && actor.role != Role.SUPER_ADMIN)
            throw BusinessRuleException("Только SUPER_ADMIN может назначать роли сотрудников")
        // Invariant 4: Cannot demote the last SUPER_ADMIN
        if (target.role == Role.SUPER_ADMIN && dto.role != Role.SUPER_ADMIN) {
            if (userRepository.countActiveByRole(Role.SUPER_ADMIN) <= 1)
                throw BusinessRuleException("Невозможно понизить последнего SUPER_ADMIN")
        }

        // Dual-control (Phase 3a): when enabled, an ESCALATION into a high-privilege role
        // (ADMIN/SUPER_ADMIN/FINANCE) is not applied directly — it queues a request a DIFFERENT
        // SUPER_ADMIN must approve. Demotions and SUPPORT grants stay single-step. NOTE: a lateral
        // move between equal-rank high-priv roles (ADMIN↔FINANCE) is single-step by design — both
        // require SUPER_ADMIN already, and the two-person value of dual-control is about *gaining*
        // privilege, not reshuffling it.
        val isHighPrivEscalation = dto.role in HIGH_PRIV_ROLES && dto.role.rank > target.role.rank
        if (staffAuthProperties.dualControlRequired && isHighPrivEscalation) {
            if (staffRoleGrantRequestRepository.existsByTargetUserIdAndStatus(id, StaffRoleGrantStatus.PENDING)) {
                throw BusinessRuleException("Для этого пользователя уже есть незакрытый запрос на повышение")
            }
            val now = Instant.now(clock)
            val saved = try {
                staffRoleGrantRequestRepository.save(
                    StaffRoleGrantRequest(
                        targetUserId = id,
                        requestedRole = dto.role,
                        requestedByUserId = requireNotNull(actor.id),
                        reason = reason,
                        expiresAt = now.plus(Duration.ofHours(staffAuthProperties.grantRequestTtlHours)),
                        createdAt = now,
                    ),
                )
            } catch (e: org.springframework.dao.DataIntegrityViolationException) {
                // Lost the race against the partial-unique (one PENDING per target) — surface as 409, not 500.
                throw BusinessRuleException("Для этого пользователя уже есть незакрытый запрос на повышение")
            }
            adminAuditService.logDangerousAction(
                action = "ROLE_GRANT_REQUESTED", actor = actor, request = request,
                entityType = "USER", entityId = id.toString(), reason = reason, newValue = dto.role.name,
            )
            val identities = identityRepository.findAllByUserId(id)
            val master = masterRepository.findByUserId(id)
            return RoleChangeResult(
                user = AdminUserDto.from(target, identities, master),
                pendingApproval = true,
                requestId = saved.id,
                message = "Запрос на повышение до ${dto.role.name} создан — нужно одобрение второго SUPER_ADMIN",
            )
        }

        val updated = applyRoleChange(target, dto.role, actor, request, reason)
        return RoleChangeResult(user = updated, pendingApproval = false)
    }

    /**
     * Applies a role change immediately: updates the role, revokes all sessions (so a demotion takes
     * effect at once), audits, and notifies the target on a staff promotion. Public so the dual-control
     * approver path ([StaffRoleGrantService.approve]) can apply an approved grant via the SAME core —
     * the approver re-validates target + approver eligibility before calling this.
     */
    @Transactional
    fun applyRoleChange(target: User, newRole: Role, actor: User, request: HttpServletRequest, reason: String): AdminUserDto {
        val id = requireNotNull(target.id)
        val oldRole = target.role.name
        userRepository.updateRole(id, newRole)
        adminAuditService.logDangerousAction(
            action = "CHANGE_USER_ROLE", actor = actor, request = request,
            entityType = "USER", entityId = id.toString(), reason = reason,
            oldValue = oldRole, newValue = newRole.name,
        )
        // Revoke all sessions so a role change (esp. a demotion) takes effect immediately —
        // the live-DB-role JwtAuthFilter already downgrades authorities on the next request,
        // this additionally kills refresh tokens so no new access token can be minted.
        refreshTokenRepository.deleteAllByUserId(id)

        val updated = userRepository.findById(id)
            .orElseThrow { NotFoundException("Пользователь не найден после обновления роли") }
        val identities = identityRepository.findAllByUserId(id)
        val master = masterRepository.findByUserId(id)

        // Notify the target when a staff role is granted (skip demotions / no email on file).
        val isStaffPromotion = newRole.isStaff && !Role.valueOf(oldRole).isStaff
        if (isStaffPromotion) {
            val email = identities.firstOrNull { it.provider == AuthProvider.EMAIL && it.verified }?.providerUserId
            if (email != null) {
                runCatching {
                    lifecycleEmailService.sendAdminRoleGranted(
                        to = email,
                        locale = java.util.Locale.forLanguageTag(updated.preferredLanguage.name.lowercase()),
                        grantedRole = newRole.name,
                        grantedBy = actor.name?.takeIf { it.isNotBlank() } ?: "Qleex super-admin",
                        grantedAt = Instant.now(clock),
                        ctaUrl = appUrlProperties.admin,
                    )
                }.onFailure { ex ->
                    // Best-effort — role change already committed; log + move on.
                    log.warn("sendAdminRoleGranted failed for user={} role={}: {}", id, newRole.name, ex.message)
                }
            }
        }

        return AdminUserDto.from(updated, identities, master)
    }

    // Status change can flip a master's visibility (BANNED / SUSPENDED / DELETED hide
    // them from the public catalog). isMasterPubliclyVisible in MasterCatalogService
    // reads this status, but the result is cached under "master-profile-slug" and
    // "masters-list". Without eviction, a banned master stays visible in the catalog
    // until their TTL elapses — final-audit M6.
    @Transactional
    @Caching(
        evict = [
            CacheEvict(value = ["master-profile-slug"], allEntries = true),
            CacheEvict(value = ["masters-list"], allEntries = true),
            CacheEvict(value = ["master-profile"], allEntries = true),
        ],
    )
    fun changeStatus(id: UUID, dto: ChangeStatusDto, actor: User, request: HttpServletRequest): AdminUserDto {
        val target = userRepository.findById(id).orElseThrow { NotFoundException("Пользователь не найден") }
        val reason = validateReason(dto.reason)

        // Role-hierarchy guards (mirror changeRole): no self-ban; only SUPER_ADMIN may change an
        // ADMIN/SUPER_ADMIN's status; never block the last active SUPER_ADMIN. Prevents a rogue
        // ADMIN from locking out peers or the root account.
        if (target.id == actor.id) {
            throw BusinessRuleException("Невозможно изменить собственный статус")
        }
        if (target.role == Role.SUPER_ADMIN) {
            if (actor.role != Role.SUPER_ADMIN) {
                throw BusinessRuleException("Только SUPER_ADMIN может менять статус SUPER_ADMIN")
            }
            if (dto.status != com.qleex.users.enums.UserStatus.ACTIVE &&
                userRepository.countActiveByRole(Role.SUPER_ADMIN) <= 1
            ) {
                throw BusinessRuleException("Невозможно заблокировать последнего SUPER_ADMIN")
            }
        }
        // ADMIN may manage SUPPORT + clients/masters only. Touching the status of a higher-or-
        // equal-privilege staff role (ADMIN / FINANCE) requires SUPER_ADMIN — FINANCE holds
        // payment-critical authorities, so a rogue ADMIN must not be able to lock it out.
        if (target.role in setOf(Role.ADMIN, Role.FINANCE) && actor.role != Role.SUPER_ADMIN) {
            throw BusinessRuleException("Только SUPER_ADMIN может менять статус сотрудника этого уровня")
        }

        val oldStatus = target.status.name
        userRepository.updateStatus(id, dto.status)
        // Trust & safety: record the why/when/who behind a ban/suspend (enforcement stays on status).
        when (dto.status) {
            com.qleex.users.enums.UserStatus.BANNED ->
                restrictionService.record(target, actor, com.qleex.trust.enums.RestrictionType.BAN, reason)
            com.qleex.users.enums.UserStatus.SUSPENDED ->
                restrictionService.record(target, actor, com.qleex.trust.enums.RestrictionType.SUSPEND, reason)
            else -> {}
        }
        adminAuditService.logDangerousAction(
            action = "CHANGE_USER_STATUS", actor = actor, request = request,
            entityType = "USER", entityId = id.toString(), reason = reason,
            oldValue = oldStatus, newValue = dto.status.name,
        )
        // Kill sessions on ban/suspend/delete (and any status change) — JwtAuthFilter already
        // rejects BLOCKED_STATUSES live, this also revokes refresh tokens.
        refreshTokenRepository.deleteAllByUserId(id)

        val updated = userRepository.findById(id)
            .orElseThrow { NotFoundException("Пользователь не найден после обновления статуса") }
        val identities = identityRepository.findAllByUserId(id)
        val master = masterRepository.findByUserId(id)

        // Best-effort master notification on freeze / ban / restore — never rolls back the status change.
        // SUSPENDED = reversible freeze; BANNED = blocked (distinct copy, not "temporary"); ACTIVE-from-
        // restricted = reactivation.
        if (master != null) {
            val previousStatus = com.qleex.users.enums.UserStatus.valueOf(oldStatus)
            try {
                when {
                    dto.status == com.qleex.users.enums.UserStatus.SUSPENDED ->
                        notificationService.notifyMasterProfileSuspended(updated.telegramMasterChatId, reason)
                    dto.status == com.qleex.users.enums.UserStatus.BANNED ->
                        notificationService.notifyMasterProfileBanned(updated.telegramMasterChatId, reason)
                    dto.status == com.qleex.users.enums.UserStatus.ACTIVE &&
                        previousStatus in setOf(
                            com.qleex.users.enums.UserStatus.SUSPENDED,
                            com.qleex.users.enums.UserStatus.BANNED,
                        ) ->
                        notificationService.notifyMasterProfileReactivated(updated.telegramMasterChatId)
                    else -> {}
                }
            } catch (e: Exception) {
                log.warn("master status-change notification failed (non-fatal): {}", e.message)
            }
        }
        return AdminUserDto.from(updated, identities, master)
    }

    @Transactional
    fun changePlatformFee(id: UUID, dto: ChangePlatformFeeDto, actor: User, request: HttpServletRequest): AdminUserDto {
        val user = userRepository.findById(id).orElseThrow { NotFoundException("Пользователь не найден") }
        val master = masterRepository.findByUserId(id)
            ?: throw BusinessRuleException("Пользователь не является мастером")
        if (dto.platformFeePercent < BigDecimal.ZERO || dto.platformFeePercent > BigDecimal(100)) {
            throw BusinessRuleException("Комиссия должна быть от 0 до 100")
        }
        val reason = validateReason(dto.reason)

        val oldFee = master.platformFeePercent.toPlainString()
        master.platformFeePercent = dto.platformFeePercent
        masterRepository.save(master)
        adminAuditService.logDangerousAction(
            action = "CHANGE_PLATFORM_FEE", actor = actor, request = request,
            entityType = "MASTER_PROFILE", entityId = master.id.toString(), reason = reason,
            oldValue = oldFee, newValue = dto.platformFeePercent.toPlainString(),
        )

        val identities = identityRepository.findAllByUserId(id)
        return AdminUserDto.from(user, identities, master)
    }

    @Transactional
    fun changeFeePromotion(
        id: UUID,
        dto: ChangeFeePromotionDto,
        actor: User,
        request: HttpServletRequest,
    ): AdminUserDto {
        val user = userRepository.findById(id).orElseThrow { NotFoundException("Пользователь не найден") }
        val master = masterRepository.findByUserId(id)
            ?: throw BusinessRuleException("Пользователь не является мастером")
        val reason = validateReason(dto.reason)

        val now = Instant.now(clock)
        // Server-side cap: 5 years. Past dates collapse to null (= clear) so we don't
        // persist stale historical timestamps that would only confuse the partial
        // index scan and the cron's window logic.
        val requested = dto.feePromotionEndsAt
        if (requested != null && requested.isAfter(now.plus(MAX_PROMO_DURATION))) {
            throw BusinessRuleException("Промо-период не может быть длиннее 5 лет")
        }
        val normalized: Instant? = requested?.takeIf { it.isAfter(now) }

        val oldEndsAt = master.feePromotionEndsAt
        val oldT7Sent = master.feePromotionT7SentAt != null
        master.feePromotionEndsAt = normalized
        // Setting a new deadline re-arms the T-7 reminder. Clearing also resets it
        // so an admin who clears+resets later gets a reminder for the new window.
        master.feePromotionT7SentAt = null
        masterRepository.save(master)

        adminAuditService.logDangerousAction(
            action = "CHANGE_FEE_PROMOTION", actor = actor, request = request,
            entityType = "MASTER_PROFILE", entityId = master.id.toString(), reason = reason,
            // Compact JSON so a future audit reader can correlate the deadline change
            // with whether the T-7 reminder flag was reset (relevant for forensic
            // "did this master receive an unexpected reminder?" questions).
            oldValue = """{"endsAt":${jsonNullable(oldEndsAt?.toString())},"t7Sent":$oldT7Sent}""",
            newValue = """{"endsAt":${jsonNullable(normalized?.toString())},"t7Sent":false,"requested":${jsonNullable(requested?.toString())}}""",
        )

        val identities = identityRepository.findAllByUserId(id)
        return AdminUserDto.from(user, identities, master)
    }

    /**
     * Trim the reason and reject if shorter than [REASON_MIN_LENGTH]. Returns the
     * trimmed value so callers don't recompute it. Bean Validation already enforces
     * `@NotBlank` and `@Size(max=500)` on raw input; this helper unifies the
     * "post-trim length floor" check that 4+ admin commands previously inlined.
     */
    // ── Phase 2b — admin session management ─────────────────────────────────
    // An admin may list/revoke ANOTHER user's sessions only if the target is strictly lower in the
    // role hierarchy (an ADMIN cannot touch a SUPER_ADMIN/ADMIN/FINANCE; SUPER_ADMIN can touch any
    // lower). The endpoint is also @PreAuthorize(PERM_CHANGE_USER_STATUS) (ADMIN+SUPER_ADMIN only).

    fun listSessions(actor: User, id: UUID): List<com.qleex.users.SessionDto> {
        val target = userRepository.findById(id).orElseThrow { NotFoundException("Пользователь не найден") }
        assertCanManageTarget(actor, target)
        return refreshTokenRepository.findAllByUserIdOrderByLastUsedAtDesc(id).map {
            com.qleex.users.SessionDto(
                id = requireNotNull(it.id),
                sessionId = it.sessionId,
                userAgent = it.userAgentShort,
                ipPrefix = it.ipPrefix,
                lastUsedAt = it.lastUsedAt,
                createdAt = it.createdAt,
                isCurrent = false, // admin is not in the target's session set
            )
        }
    }

    @Transactional
    fun revokeSession(actor: User, id: UUID, rowId: UUID, reason: String, request: HttpServletRequest) {
        val target = userRepository.findById(id).orElseThrow { NotFoundException("Пользователь не найден") }
        assertCanManageTarget(actor, target)
        val cleanReason = validateReason(reason)
        val rt = refreshTokenRepository.findById(rowId).orElse(null)
            ?: throw NotFoundException("Сессия не найдена")
        if (rt.user.id != id) throw NotFoundException("Сессия не найдена") // cross-user id-guessing guard
        refreshTokenRepository.delete(rt)
        adminAuditService.logDangerousAction(
            action = "ADMIN_REVOKE_SESSION", actor = actor, request = request,
            entityType = "REFRESH_TOKEN", entityId = rt.sessionId.toString(),
            reason = cleanReason, newValue = id.toString(),
        )
    }

    @Transactional
    fun revokeAllSessions(actor: User, id: UUID, reason: String, request: HttpServletRequest): Int {
        val target = userRepository.findById(id).orElseThrow { NotFoundException("Пользователь не найден") }
        assertCanManageTarget(actor, target)
        val cleanReason = validateReason(reason)
        val count = refreshTokenRepository.findAllByUserIdOrderByLastUsedAtDesc(id).size
        refreshTokenRepository.deleteAllByUserId(id)
        adminAuditService.logDangerousAction(
            action = "ADMIN_REVOKE_ALL_SESSIONS", actor = actor, request = request,
            entityType = "USER", entityId = id.toString(),
            reason = cleanReason, newValue = count.toString(),
        )
        return count
    }

    private fun assertCanManageTarget(actor: User, target: User) {
        if (target.id == actor.id) {
            throw BusinessRuleException("Используйте управление собственными сессиями")
        }
        if (actor.role.rank <= target.role.rank) {
            throw BusinessRuleException("Недостаточно прав для управления сессиями этого пользователя")
        }
    }

    private fun validateReason(raw: String): String {
        val trimmed = raw.trim()
        if (trimmed.length < REASON_MIN_LENGTH) {
            throw BusinessRuleException("Причина должна быть не менее $REASON_MIN_LENGTH символов")
        }
        return trimmed
    }

    private fun jsonNullable(value: String?): String =
        if (value == null) "null" else """"${value.replace("\"", "\\\"")}""""

    companion object {
        private const val REASON_MIN_LENGTH = 5
        private val MAX_PROMO_DURATION: Duration = Duration.ofDays(5L * 365L)
        // High-privilege roles whose GRANT is dual-controlled. FINANCE holds payments perms
        // (force-capture/payouts/platform-fee) so it's as sensitive as ADMIN (V79 relaxed the CHECK).
        private val HIGH_PRIV_ROLES = setOf(Role.ADMIN, Role.SUPER_ADMIN, Role.FINANCE)
    }
}

/**
 * Outcome of [AdminUserCommandService.changeRole]. When [pendingApproval] is true the role was NOT
 * applied — a dual-control request ([requestId]) was queued for a second SUPER_ADMIN; [user] reflects
 * the unchanged target. Otherwise the role was applied and [user] is the updated record.
 */
data class RoleChangeResult(
    val user: AdminUserDto,
    val pendingApproval: Boolean,
    val requestId: UUID? = null,
    val message: String? = null,
)
