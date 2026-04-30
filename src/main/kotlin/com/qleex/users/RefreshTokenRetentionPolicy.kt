package com.qleex.users

import com.qleex.retention.RetentionPolicy
import org.springframework.stereotype.Component
import java.time.Instant

/**
 * Refresh tokens past their `expires_at` are useless and PII —
 * holding them violates 152-ФЗ "no retention without basis" rule.
 * Cleanup uses the token's own expires_at column, not a wall-clock
 * cutoff, so this policy ignores [now] and delegates entirely.
 */
@Component
class RefreshTokenRetentionPolicy(
    private val cleanupService: RefreshTokenCleanupService,
) : RetentionPolicy {

    override val name: String = "refresh_tokens"

    override fun cleanup(now: Instant): Int = cleanupService.deleteExpired()
}
