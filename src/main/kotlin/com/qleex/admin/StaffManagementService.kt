package com.qleex.admin

import com.qleex.audit.AdminAuditService
import com.qleex.auth.AccountContext
import com.qleex.auth.staff.StaffPasswordPolicy
import com.qleex.auth.staffinvite.StaffInviteTokenService
import com.qleex.common.config.AppUrlProperties
import com.qleex.common.exception.BusinessRuleException
import com.qleex.common.exception.NotFoundException
import com.qleex.notifications.transport.LifecycleEmailService
import com.qleex.users.entity.User
import com.qleex.users.entity.UserAuthIdentity
import com.qleex.users.enums.AuthProvider
import com.qleex.users.enums.Role
import com.qleex.users.repository.RefreshTokenRepository
import com.qleex.users.repository.UserAuthIdentityRepository
import com.qleex.users.repository.UserRepository
import jakarta.servlet.http.HttpServletRequest
import org.slf4j.LoggerFactory
import org.springframework.security.crypto.password.PasswordEncoder
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.util.UUID

/**
 * SUPER_ADMIN/ADMIN staff provisioning. Permission split: only SUPER_ADMIN may create/remove
 * ADMINs; any ADMIN may create/remove SUPPORTs. New staff are invited (unverified EMAIL identity
 * + temp password + confirm-email link); login is blocked until the link is consumed (verified)
 * and the temp password is changed.
 */
@Service
class StaffManagementService(
    private val userRepository: UserRepository,
    private val identityRepository: UserAuthIdentityRepository,
    private val refreshTokenRepository: RefreshTokenRepository,
    private val staffInviteTokenService: StaffInviteTokenService,
    private val passwordEncoder: PasswordEncoder,
    private val lifecycleEmailService: LifecycleEmailService,
    private val appUrlProperties: AppUrlProperties,
    private val adminAuditService: AdminAuditService,
) {
    private val log = LoggerFactory.getLogger(StaffManagementService::class.java)

    data class StaffEntry(
        val id: UUID,
        val name: String?,
        val email: String?,
        val role: Role,
        val status: String,
        val invitePending: Boolean,
    )

    /** SUPER_ADMIN→ADMIN|SUPPORT; ADMIN→SUPPORT only. */
    private fun assertCanManage(actor: User, targetRole: Role) {
        val allowed = when (targetRole) {
            Role.ADMIN -> actor.role == Role.SUPER_ADMIN
            Role.SUPPORT -> actor.role == Role.SUPER_ADMIN || actor.role == Role.ADMIN
            else -> false
        }
        if (!allowed) throw BusinessRuleException("Недостаточно прав для управления ролью ${targetRole.name}")
    }

    @Transactional
    fun listStaff(): List<StaffEntry> =
        userRepository.findAll()
            .filter { it.role.isStaff }
            .map { u ->
                val emailId = identityRepository.findAllByUserId(u.id!!)
                    .firstOrNull { it.provider == AuthProvider.EMAIL }
                StaffEntry(
                    id = u.id!!,
                    name = u.name,
                    email = emailId?.providerUserId,
                    role = u.role,
                    status = u.status.name,
                    invitePending = emailId == null || !emailId.verified,
                )
            }

    @Transactional
    fun createStaff(actor: User, email: String, name: String, role: Role, request: HttpServletRequest): StaffEntry {
        if (role != Role.ADMIN && role != Role.SUPPORT) {
            throw BusinessRuleException("Через приглашение можно создать только ADMIN или SUPPORT")
        }
        assertCanManage(actor, role)
        val normalized = email.trim().lowercase()
        identityRepository.findByProviderAndProviderUserIdAndAccountContext(
            AuthProvider.EMAIL, normalized, AccountContext.CLIENT,
        )?.let { throw BusinessRuleException("Пользователь с такой почтой уже существует") }

        val tempPassword = StaffPasswordPolicy.generateTemporary()
        val user = userRepository.save(
            User(role = role, accountContext = AccountContext.CLIENT, name = name).apply {
                passwordHash = passwordEncoder.encode(tempPassword)
                mustChangePassword = true
            },
        )
        identityRepository.save(
            UserAuthIdentity(
                user = user,
                provider = AuthProvider.EMAIL,
                providerUserId = normalized,
                verified = false,
                accountContext = AccountContext.CLIENT,
            ),
        )
        // Audit BEFORE sendInvite: issue() commits the invite-token row in a REQUIRES_NEW
        // tx, so if a later statement in this outer tx threw, the token would survive a
        // rollback that wiped the user — orphaning it (and blocking re-create on the dup-email
        // guard). Keep the token-issuing call last so nothing after it can fail the outer tx.
        adminAuditService.logDangerousAction(
            action = "STAFF_CREATED", actor = actor, request = request,
            entityType = "USER", entityId = user.id.toString(), reason = "invite",
            newValue = role.name,
        )
        sendInvite(normalized, role, tempPassword)
        return StaffEntry(user.id!!, name, normalized, role, user.status.name, invitePending = true)
    }

    @Transactional
    fun reinvite(actor: User, id: UUID, request: HttpServletRequest) {
        val target = userRepository.findById(id).orElseThrow { NotFoundException("Сотрудник не найден") }
        if (!target.role.isStaff) throw BusinessRuleException("Пользователь не является сотрудником")
        assertCanManage(actor, target.role)
        val emailId = identityRepository.findAllByUserId(id).firstOrNull { it.provider == AuthProvider.EMAIL }
            ?: throw BusinessRuleException("У сотрудника нет email-идентичности")
        val tempPassword = StaffPasswordPolicy.generateTemporary()
        target.passwordHash = passwordEncoder.encode(tempPassword)
        target.mustChangePassword = true
        userRepository.save(target)
        refreshTokenRepository.deleteAllByUserId(id)
        // Audit before sendInvite (see createStaff): keep the token-issuing call last.
        adminAuditService.logDangerousAction(
            action = "STAFF_REINVITED", actor = actor, request = request,
            entityType = "USER", entityId = id.toString(), reason = "reinvite",
        )
        sendInvite(emailId.providerUserId, target.role, tempPassword)
    }

    @Transactional
    fun removeStaff(actor: User, id: UUID, request: HttpServletRequest) {
        val target = userRepository.findById(id).orElseThrow { NotFoundException("Сотрудник не найден") }
        if (!target.role.isStaff) throw BusinessRuleException("Пользователь не является сотрудником")
        if (target.id == actor.id) throw BusinessRuleException("Невозможно удалить самого себя")
        assertCanManage(actor, target.role)
        if (target.role == Role.SUPER_ADMIN) throw BusinessRuleException("SUPER_ADMIN нельзя удалить через эту операцию")

        val emailId = identityRepository.findAllByUserId(id).firstOrNull { it.provider == AuthProvider.EMAIL }
        emailId?.let { staffInviteTokenService.revoke(it.providerUserId) }
        val oldRole = target.role.name
        userRepository.updateRole(id, Role.CLIENT)
        refreshTokenRepository.deleteAllByUserId(id)
        adminAuditService.logDangerousAction(
            action = "STAFF_REMOVED", actor = actor, request = request,
            entityType = "USER", entityId = id.toString(), reason = "removed",
            oldValue = oldRole, newValue = Role.CLIENT.name,
        )
    }

    /**
     * Change a staff member's email = re-invite to the new address: point the EMAIL identity at
     * the new (unverified) address, reset to a temp password (must-change), revoke sessions, and
     * send the confirm-email + temp-password invite to the NEW address. Login stays blocked until
     * the new address is confirmed. Same hierarchy rules as create/remove.
     */
    @Transactional
    fun changeStaffEmail(actor: User, id: UUID, newEmail: String, request: HttpServletRequest) {
        val target = userRepository.findByIdForUpdate(id) ?: throw NotFoundException("Сотрудник не найден")
        if (!target.role.isStaff) throw BusinessRuleException("Пользователь не является сотрудником")
        assertCanManage(actor, target.role)
        val normalized = newEmail.trim().lowercase()

        val emailId = identityRepository.findAllByUserId(id).firstOrNull { it.provider == AuthProvider.EMAIL }
            ?: throw BusinessRuleException("У сотрудника нет email-идентичности")
        val oldEmail = emailId.providerUserId
        if (normalized == oldEmail) throw BusinessRuleException("Новая почта совпадает с текущей")
        // Reject if the address is already taken by a DIFFERENT user.
        identityRepository.findByProviderAndProviderUserIdAndAccountContext(
            AuthProvider.EMAIL, normalized, AccountContext.CLIENT,
        )?.let { if (it.user.id != id) throw BusinessRuleException("Пользователь с такой почтой уже существует") }

        emailId.providerUserId = normalized
        emailId.verified = false
        identityRepository.save(emailId)
        val tempPassword = StaffPasswordPolicy.generateTemporary()
        target.passwordHash = passwordEncoder.encode(tempPassword)
        target.mustChangePassword = true
        userRepository.save(target)
        refreshTokenRepository.deleteAllByUserId(id)
        staffInviteTokenService.revoke(oldEmail) // drop any pending token for the old address
        adminAuditService.logDangerousAction(
            action = "STAFF_EMAIL_CHANGED", actor = actor, request = request,
            entityType = "USER", entityId = id.toString(), reason = "email change",
            oldValue = oldEmail, newValue = normalized,
        )
        sendInvite(normalized, target.role, tempPassword)
    }

    /** Consume an invite token → mark the staff EMAIL identity verified (unblocks login). */
    @Transactional
    fun confirmEmail(rawToken: String) {
        val consumed = staffInviteTokenService.consume(rawToken)
        val identity = identityRepository.findByProviderAndProviderUserIdAndAccountContext(
            AuthProvider.EMAIL, consumed.identifier, AccountContext.CLIENT,
        ) ?: throw BusinessRuleException("Идентичность не найдена")
        identity.verified = true
        identityRepository.save(identity)
    }

    private fun sendInvite(email: String, role: Role, tempPassword: String) {
        val issued = staffInviteTokenService.issue(email, role)
        // Route the confirm link to the recipient's own sub-site so they land + then sign in on
        // the right host (support → support.*, admins → admin.*). Falls back to admin if the
        // support host isn't configured.
        val path = "/auth/confirm-email#token=${issued.rawToken}"
        val confirmUrl = if (role == Role.SUPPORT) appUrlProperties.supportUrl(path) else appUrlProperties.adminUrl(path)
        runCatching {
            lifecycleEmailService.sendStaffInvite(
                to = email,
                locale = java.util.Locale.forLanguageTag("ru"),
                targetRole = role.name,
                confirmUrl = confirmUrl,
                tempPassword = tempPassword,
            )
        }.onFailure { log.warn("Failed to send staff invite email to {}: {}", email, it.message) }
    }
}
