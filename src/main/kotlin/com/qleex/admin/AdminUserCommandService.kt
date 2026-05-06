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
import com.qleex.users.entity.User
import com.qleex.users.enums.Role
import com.qleex.users.repository.UserAuthIdentityRepository
import com.qleex.users.repository.UserRepository
import jakarta.servlet.http.HttpServletRequest
import org.springframework.cache.annotation.CacheEvict
import org.springframework.cache.annotation.Caching
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.math.BigDecimal
import java.util.UUID

@Service
class AdminUserCommandService(
    private val userRepository: UserRepository,
    private val identityRepository: UserAuthIdentityRepository,
    private val masterRepository: MasterProfileRepository,
    private val adminAuditService: AdminAuditService,
) {

    @Transactional
    fun changeRole(id: UUID, dto: ChangeRoleDto, actor: User, request: HttpServletRequest): AdminUserDto {
        val target = userRepository.findById(id).orElseThrow { NotFoundException("Пользователь не найден") }
        val reason = dto.reason.trim()
        if (reason.length < 5) throw BusinessRuleException("Причина должна быть не менее 5 символов")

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
            if (userRepository.countByRole(Role.SUPER_ADMIN) <= 1)
                throw BusinessRuleException("Невозможно понизить последнего SUPER_ADMIN")
        }

        val oldRole = target.role.name
        userRepository.updateRole(id, dto.role)
        adminAuditService.logDangerousAction(
            action = "CHANGE_USER_ROLE", actor = actor, request = request,
            entityType = "USER", entityId = id.toString(), reason = reason,
            oldValue = oldRole, newValue = dto.role.name,
        )

        val updated = userRepository.findById(id).get()
        val identities = identityRepository.findAllByUserId(id)
        val master = masterRepository.findByUserId(id)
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
        val reason = dto.reason.trim()
        if (reason.length < 5) throw BusinessRuleException("Причина должна быть не менее 5 символов")

        val oldStatus = target.status.name
        userRepository.updateStatus(id, dto.status)
        adminAuditService.logDangerousAction(
            action = "CHANGE_USER_STATUS", actor = actor, request = request,
            entityType = "USER", entityId = id.toString(), reason = reason,
            oldValue = oldStatus, newValue = dto.status.name,
        )

        val updated = userRepository.findById(id).get()
        val identities = identityRepository.findAllByUserId(id)
        val master = masterRepository.findByUserId(id)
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
        val reason = dto.reason.trim()
        if (reason.length < 5) throw BusinessRuleException("Причина должна быть не менее 5 символов")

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
        val reason = dto.reason.trim()
        if (reason.length < 5) throw BusinessRuleException("Причина должна быть не менее 5 символов")

        val oldValue = master.feePromotionEndsAt?.toString() ?: "null"
        master.feePromotionEndsAt = dto.feePromotionEndsAt
        // Setting a new deadline re-arms the T-7 reminder so the master is warned
        // again before the new window expires. Clearing the deadline (null) also
        // resets the flag — there's nothing to remind about, and an admin who
        // clears+resets later expects the reminder to fire for the new window.
        master.feePromotionT7SentAt = null
        masterRepository.save(master)
        adminAuditService.logDangerousAction(
            action = "CHANGE_FEE_PROMOTION", actor = actor, request = request,
            entityType = "MASTER_PROFILE", entityId = master.id.toString(), reason = reason,
            oldValue = oldValue, newValue = dto.feePromotionEndsAt?.toString() ?: "null",
        )

        val identities = identityRepository.findAllByUserId(id)
        return AdminUserDto.from(user, identities, master)
    }
}
