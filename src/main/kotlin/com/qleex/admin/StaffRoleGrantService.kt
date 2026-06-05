package com.qleex.admin

import com.qleex.admin.dto.AdminUserDto
import com.qleex.audit.AdminAuditService
import com.qleex.audit.AuditService
import com.qleex.common.exception.BusinessRuleException
import com.qleex.common.exception.NotFoundException
import com.qleex.users.entity.User
import com.qleex.users.enums.AuthProvider
import com.qleex.users.enums.Role
import com.qleex.users.enums.UserStatus
import com.qleex.users.repository.UserAuthIdentityRepository
import com.qleex.users.repository.UserRepository
import jakarta.servlet.http.HttpServletRequest
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Clock
import java.time.Instant
import java.util.UUID

/**
 * Dual-control lifecycle for high-privilege role grants (Phase 3a). A grant requested via
 * [AdminUserCommandService.changeRole] (while dual-control is on) lands here as PENDING; a DIFFERENT
 * SUPER_ADMIN approves → the role is applied via [AdminUserCommandService.applyRoleChange] (one tx,
 * re-validated). Mirrors the V56 two-operator rule: approver ∉ {requester, target}, status-gated,
 * pessimistic-locked, audited on every transition.
 */
@Service
class StaffRoleGrantService(
    private val requestRepository: StaffRoleGrantRequestRepository,
    private val userRepository: UserRepository,
    private val identityRepository: UserAuthIdentityRepository,
    private val adminUserCommandService: AdminUserCommandService,
    private val adminAuditService: AdminAuditService,
    private val auditService: AuditService,
    private val clock: Clock,
) {

    fun listPending(): List<StaffRoleGrantDto> =
        requestRepository.findByStatusOrderByCreatedAtDesc(StaffRoleGrantStatus.PENDING)
            .filter { it.expiresAt.isAfter(Instant.now(clock)) } // hide past-TTL even before the sweep runs
            .map(::toDto)

    @Transactional
    fun approve(requestId: UUID, notes: String?, approver: User, request: HttpServletRequest): AdminUserDto {
        val req = requestRepository.findByIdForUpdate(requestId) ?: throw NotFoundException("Запрос не найден")
        if (req.status != StaffRoleGrantStatus.PENDING) throw BusinessRuleException("Запрос уже обработан")
        if (req.expiresAt.isBefore(Instant.now(clock))) {
            req.status = StaffRoleGrantStatus.EXPIRED
            req.resolvedAt = Instant.now(clock)
            requestRepository.save(req)
            throw BusinessRuleException("Срок запроса истёк")
        }
        // Two-operator rule (mirrors V56): only a SUPER_ADMIN, and never the requester or the target.
        if (approver.role != Role.SUPER_ADMIN) throw BusinessRuleException("Одобрять может только SUPER_ADMIN")
        if (req.requestedByUserId == approver.id) throw BusinessRuleException("Самоодобрение запрещено")
        if (req.targetUserId == approver.id) throw BusinessRuleException("Нельзя одобрять собственное повышение")

        val target = userRepository.findById(req.targetUserId)
            .orElseThrow { NotFoundException("Целевой пользователь не найден") }
        if (target.status != UserStatus.ACTIVE) throw BusinessRuleException("Целевой аккаунт неактивен")

        // Stale-request guard: the target's role may have changed during the TTL. Only apply if this
        // is STILL an escalation (target strictly below the requested role). Without this, approving a
        // stale ADMIN request for someone since promoted to SUPER_ADMIN would silently DOWNGRADE them.
        if (target.role.rank >= req.requestedRole.rank) {
            expire(req, "target_already_${target.role.name}")
            throw BusinessRuleException("Запрос устарел: у пользователя уже роль ${target.role.name}")
        }
        // The initiator must still be a SUPER_ADMIN at approval time (they may have been demoted).
        // Expire the now-unapprovable request so it doesn't keep the target's PENDING slot locked.
        val requester = userRepository.findById(req.requestedByUserId).orElse(null)
        if (requester == null || requester.role != Role.SUPER_ADMIN) {
            expire(req, "requester_demoted")
            throw BusinessRuleException("Инициатор запроса больше не SUPER_ADMIN")
        }

        val applied = adminUserCommandService.applyRoleChange(
            target, req.requestedRole, approver, request,
            "Dual-control approval" + (notes?.takeIf { it.isNotBlank() }?.let { ": $it" } ?: ""),
        )
        req.status = StaffRoleGrantStatus.APPROVED
        req.approvedByUserId = approver.id
        req.resolutionNotes = notes
        req.resolvedAt = Instant.now(clock)
        requestRepository.save(req)
        adminAuditService.logDangerousAction(
            action = "ROLE_GRANT_APPROVED", actor = approver, request = request,
            entityType = "USER", entityId = req.targetUserId.toString(),
            reason = notes ?: "approved", newValue = req.requestedRole.name,
        )
        return applied
    }

    @Transactional
    fun reject(requestId: UUID, notes: String?, approver: User, request: HttpServletRequest) {
        val req = requestRepository.findByIdForUpdate(requestId) ?: throw NotFoundException("Запрос не найден")
        if (req.status != StaffRoleGrantStatus.PENDING) throw BusinessRuleException("Запрос уже обработан")
        if (approver.role != Role.SUPER_ADMIN) throw BusinessRuleException("Отклонять может только SUPER_ADMIN")
        // Two-operator integrity: the requester / target can't resolve their own request (mirrors approve).
        if (req.requestedByUserId == approver.id) throw BusinessRuleException("Нельзя отклонять собственный запрос")
        if (req.targetUserId == approver.id) throw BusinessRuleException("Нельзя отклонять собственное повышение")
        req.status = StaffRoleGrantStatus.REJECTED
        req.approvedByUserId = approver.id
        req.resolutionNotes = notes
        req.resolvedAt = Instant.now(clock)
        requestRepository.save(req)
        adminAuditService.logDangerousAction(
            action = "ROLE_GRANT_REJECTED", actor = approver, request = request,
            entityType = "USER", entityId = req.targetUserId.toString(),
            reason = notes ?: "rejected", newValue = req.requestedRole.name,
        )
    }

    /** Expiry sweep (called by StaffAccessExpiryScheduler): marks past-TTL PENDING requests EXPIRED. */
    @Transactional
    fun expireStaleRequests(): Int {
        val now = Instant.now(clock)
        val expired = requestRepository.findExpired(now)
        expired.forEach {
            it.status = StaffRoleGrantStatus.EXPIRED
            it.resolvedAt = now
            auditService.log(
                action = "ROLE_GRANT_EXPIRED", actorId = null, entityType = "USER",
                entityId = it.targetUserId.toString(),
                metadata = """{"requestedRole":"${it.requestedRole.name}"}""",
            )
        }
        requestRepository.saveAll(expired)
        return expired.size
    }

    /** Mark a no-longer-applicable PENDING request EXPIRED + audit, freeing the target's PENDING slot. */
    private fun expire(req: StaffRoleGrantRequest, reason: String) {
        req.status = StaffRoleGrantStatus.EXPIRED
        req.resolvedAt = Instant.now(clock)
        requestRepository.save(req)
        auditService.log(
            action = "ROLE_GRANT_EXPIRED", actorId = null, entityType = "USER",
            entityId = req.targetUserId.toString(),
            metadata = """{"reason":"$reason","requestedRole":"${req.requestedRole.name}"}""",
        )
    }

    private fun toDto(r: StaffRoleGrantRequest) = StaffRoleGrantDto(
        id = requireNotNull(r.id),
        targetUserId = r.targetUserId,
        targetEmail = emailOf(r.targetUserId),
        requestedRole = r.requestedRole.name,
        requestedByEmail = emailOf(r.requestedByUserId),
        createdAt = r.createdAt,
        expiresAt = r.expiresAt,
    )

    private fun emailOf(userId: UUID): String? =
        identityRepository.findAllByUserId(userId)
            .firstOrNull { it.provider == AuthProvider.EMAIL && it.verified }
            ?.providerUserId
}

/** A pending dual-control grant request, for the «Админы» approval queue. */
data class StaffRoleGrantDto(
    val id: UUID,
    val targetUserId: UUID,
    val targetEmail: String?,
    val requestedRole: String,
    val requestedByEmail: String?,
    val createdAt: Instant,
    val expiresAt: Instant,
)
