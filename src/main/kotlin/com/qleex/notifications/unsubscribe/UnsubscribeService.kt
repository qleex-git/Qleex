package com.qleex.notifications.unsubscribe

import com.qleex.audit.AuditService
import com.qleex.retention.entity.NotificationCategoryOptOut
import com.qleex.retention.enums.SuppressionCategory
import com.qleex.retention.repository.NotificationCategoryOptOutRepository
import com.qleex.users.repository.UserRepository
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.util.UUID

/**
 * Apply a verified unsubscribe token: write a [NotificationCategoryOptOut] row (if not
 * already present) + audit the event. Idempotent — the same token can be POSTed any number
 * of times within its TTL and the user stays opted out without duplicate audit rows.
 *
 * Called from:
 *  - `UnsubscribeController.handlePost` after `UnsubscribeTokenService.verify` returned Valid.
 *  - `PostboxWebhookEventDispatcher` when a `Subscription` / `SubscriptionChange` webhook
 *    fires (Postbox's own one-click in marketing-stream emails) — same effect.
 */
@Service
class UnsubscribeService(
    private val optOutRepository: NotificationCategoryOptOutRepository,
    private val userRepository: UserRepository,
    private val auditService: AuditService,
) {
    private val log = LoggerFactory.getLogger(UnsubscribeService::class.java)

    /**
     * Apply opt-out for `userId` × `category`. Returns true if a new row was created, false
     * if the user was already opted out.
     *
     * **Audit emission is idempotent on the opt-out row, not the request.** Only the first
     * call that flips the state writes an audit row. Re-clicks (mailbox client resends,
     * Postbox SubscriptionChange replays, attacker holding a still-valid 30-day token) are
     * counted via the `notification.email.unsubscribe{outcome=already_applied}` Micrometer
     * tag in [UnsubscribeController] — that is the bounded traceability surface. Writing an
     * audit row on every re-click previously turned a leaked token into an amplifier for
     * `audit_events` growth; the V25 hash chain itself isn't compromised, but unbounded row
     * insertion pressures the chain lock + retention scheduler. Plan §I requires
     * "idempotent (hash of token used as a uniqueness key on the audit log row)" — using
     * the opt-out row state as the dedup key is functionally equivalent for the case where
     * tokens cover (userId × category) and there's no scenario in which a new token to the
     * same target should re-audit.
     */
    @Transactional
    fun applyOptOut(userId: UUID, category: SuppressionCategory, source: String): Boolean {
        val alreadyOptedOut = optOutRepository.existsByUserIdAndCategory(userId, category)
        if (alreadyOptedOut) {
            log.debug("Unsubscribe re-applied (already opted out, no audit): userId={}, category={}, source={}", userId, category, source)
            return false
        }

        val user = userRepository.findById(userId).orElseThrow {
            IllegalStateException("Unsubscribe applied for unknown userId=$userId — should never happen because token verifier doesn't issue tokens for non-existent users; investigate as a possible token-secret leak.")
        }
        optOutRepository.save(NotificationCategoryOptOut(user = user, category = category))
        log.info("Unsubscribe applied: userId={}, category={}, source={}", userId, category, source)

        auditService.log(
            action = "NOTIFICATION_OPT_OUT_APPLIED",
            actorId = userId,
            entityType = "NOTIFICATION_CATEGORY",
            entityId = category.name,
            metadata = """{"source":"$source"}""",
            reason = "User one-click unsubscribed via $source",
        )

        return true
    }
}
