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
}
