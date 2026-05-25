package com.qleex.users.repository

import com.qleex.users.entity.TelegramLinkToken
import org.springframework.data.jpa.repository.JpaRepository
import java.time.Instant
import java.util.UUID

interface TelegramLinkTokenRepository : JpaRepository<TelegramLinkToken, UUID> {
    fun findByTokenAndUsedAtIsNullAndExpiresAtAfter(token: String, now: Instant): TelegramLinkToken?

    /**
     * Stage 4 idempotent-issue path — return the user's most recent unused,
     * non-expired link token (if any). Lets [IdentityManagementService.requestTelegramLink]
     * reuse instead of accumulating dead rows on rapid re-click.
     */
    fun findFirstByUserIdAndUsedAtIsNullAndExpiresAtAfterOrderByCreatedAtDesc(
        userId: UUID,
        now: Instant,
    ): TelegramLinkToken?
}
