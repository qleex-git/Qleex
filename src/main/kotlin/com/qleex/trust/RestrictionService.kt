package com.qleex.trust

import com.qleex.trust.dto.UserRestrictionDto
import com.qleex.trust.entity.UserRestriction
import com.qleex.trust.enums.RestrictionType
import com.qleex.trust.repository.UserRestrictionRepository
import com.qleex.users.entity.User
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Clock
import java.time.Instant
import java.util.UUID

/**
 * Records the audit/reason layer behind a ban/suspend. Enforcement stays on users.status
 * (JwtAuthFilter) — this service does NOT block anyone, it only documents the action.
 */
@Service
class RestrictionService(
    private val restrictionRepository: UserRestrictionRepository,
    private val clock: Clock,
) {
    @Transactional
    fun record(target: User, actor: User, type: RestrictionType, reason: String) {
        restrictionRepository.save(
            UserRestriction(
                user = target, type = type, reason = reason, createdBy = actor,
                createdAt = Instant.now(clock),
            ),
        )
    }

    @Transactional(readOnly = true)
    fun history(userId: UUID): List<UserRestrictionDto> =
        restrictionRepository.findByUserIdOrderByCreatedAtDesc(userId).map { UserRestrictionDto.from(it) }

    /**
     * Reason behind the CURRENT account restriction, matched to the user's status:
     * the most-recent (not-lifted) BAN row when the account is BANNED, or SUSPEND
     * row when SUSPENDED. `null` for an ACTIVE (or otherwise unrestricted) account,
     * or when no restriction row was recorded. Drives the master-cabinet account
     * banner (MasterProfileService.buildProfileDto).
     */
    @Transactional(readOnly = true)
    fun activeRestrictionReason(userId: UUID, status: com.qleex.users.enums.UserStatus): String? {
        val type = when (status) {
            com.qleex.users.enums.UserStatus.BANNED -> RestrictionType.BAN
            com.qleex.users.enums.UserStatus.SUSPENDED -> RestrictionType.SUSPEND
            else -> return null
        }
        return restrictionRepository.findByUserIdOrderByCreatedAtDesc(userId)
            .firstOrNull { it.type == type && it.liftedAt == null }
            ?.reason
    }
}
