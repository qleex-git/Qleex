package com.qleex.auth.staff

import com.qleex.auth.StaffAuthProperties
import com.qleex.common.config.AppUrlProperties
import com.qleex.common.exception.BusinessRuleException
import com.qleex.common.exception.NotFoundException
import com.qleex.notifications.transport.LifecycleEmailService
import com.qleex.users.enums.AuthProvider
import com.qleex.users.repository.RefreshTokenRepository
import com.qleex.users.repository.UserAuthIdentityRepository
import com.qleex.users.repository.UserRepository
import org.slf4j.LoggerFactory
import org.springframework.security.authentication.BadCredentialsException
import org.springframework.security.crypto.password.PasswordEncoder
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Clock
import java.time.Instant
import java.util.UUID

/**
 * Self-service password change for a logged-in staff member. Clears the [User.mustChangePassword]
 * flag (lifting the temp-password block) and revokes all sessions so a fresh login on the new
 * password is required everywhere. Separate from StaffAuthService to avoid widening that service's
 * (cycle-broken) constructor.
 */
@Service
class StaffPasswordService(
    private val userRepository: UserRepository,
    private val userAuthIdentityRepository: UserAuthIdentityRepository,
    private val refreshTokenRepository: RefreshTokenRepository,
    private val passwordEncoder: PasswordEncoder,
    private val lifecycleEmailService: LifecycleEmailService,
    private val appUrlProperties: AppUrlProperties,
    private val staffAuthProperties: StaffAuthProperties,
    private val breachedPasswordChecker: BreachedPasswordChecker,
    private val clock: Clock,
) {
    private val log = LoggerFactory.getLogger(StaffPasswordService::class.java)

    @Transactional
    fun changeOwnPassword(userId: UUID, currentPassword: String, newPassword: String) {
        // Pessimistic lock: a double-submit must not let two requests both pass the current-password
        // check and race their writes (mirrors staffLoginStep1/Verify on the same row).
        val user = userRepository.findByIdForUpdate(userId) ?: throw NotFoundException("Пользователь не найден")
        if (!user.role.isStaff) throw BusinessRuleException("Смена пароля доступна только сотрудникам")

        val hash = user.passwordHash
        if (hash == null || !passwordEncoder.matches(currentPassword, hash)) {
            throw BadCredentialsException("Текущий пароль неверен")
        }
        StaffPasswordPolicy.validate(newPassword, staffAuthProperties)
        breachedPasswordChecker.check(newPassword) // Phase 3c — reject known-breached (fail-open)
        if (passwordEncoder.matches(newPassword, hash)) {
            throw BusinessRuleException("Новый пароль должен отличаться от текущего")
        }

        user.passwordHash = passwordEncoder.encode(newPassword)
        user.passwordChangedAt = Instant.now(clock)
        user.mustChangePassword = false
        user.failedLoginAttempts = 0
        user.lockedUntil = null
        userRepository.save(user)
        // Force re-login everywhere on the new password.
        refreshTokenRepository.deleteAllByUserId(userId)

        // Best-effort security alert (after save — a Postbox blip must not roll back the change).
        userAuthIdentityRepository.findAllByUserId(userId)
            .firstOrNull { it.provider == AuthProvider.EMAIL && it.verified }
            ?.providerUserId
            ?.let { email ->
                runCatching {
                    lifecycleEmailService.sendPasswordChanged(
                        to = email,
                        locale = user.preferredLanguage.toLocale(),
                        changedAt = Instant.now(clock),
                        requesterContext = "Self-service change",
                        recoveryUrl = appUrlProperties.clientUrl("/auth/recover"),
                        // Аудит 2026-08-01: без аудитории сотруднику уходил клиентский шаблон.
                        audience = com.qleex.auth.StaffAudience.fromRole(user.role),
                    )
                }.onFailure { log.warn("Failed to send password-changed email for userId={}", userId, it) }
            }
    }
}
