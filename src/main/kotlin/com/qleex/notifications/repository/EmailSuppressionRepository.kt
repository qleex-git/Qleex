package com.qleex.notifications.repository

import com.qleex.notifications.entity.EmailSuppression
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.stereotype.Repository
import java.time.Instant

@Repository
interface EmailSuppressionRepository : JpaRepository<EmailSuppression, String> {
    /**
     * Pre-send check. The query hits the PK index directly — sub-millisecond
     * regardless of suppression-table size. Returning Boolean (rather than
     * Optional<EmailSuppression>) keeps callers from accidentally leaking the
     * full row through a log line or response payload.
     */
    fun existsByEmail(email: String): Boolean

    /**
     * PR-28 §10.4 — rolling-window growth count for the
     * `notification.email.suppression.growth_rate_1h` gauge (sender-
     * reputation early-warning signal). The query uses the `created_at`
     * column; an index on `created_at` is required for sub-second
     * response on tables with >100K rows. Verify in V42 / a follow-up
     * migration when suppression volume grows.
     *
     * Returns Long (not Int) — suppression list can in principle grow
     * past Int.MAX_VALUE during a sustained reputation incident; we
     * never want the gauge to overflow silently.
     */
    fun countByCreatedAtGreaterThanEqual(createdAt: Instant): Long

    /**
     * Per-reason variant of [countByCreatedAtGreaterThanEqual]. Lets the
     * dashboard distinguish a HARD_BOUNCE spike (reputation event —
     * domain or IP just got demoted by an inbox provider) from a
     * COMPLAINT spike (content / send-pattern problem — recipients
     * marking us as spam) from a MANUAL spike (operator action —
     * usually a 152-ФЗ batch unsubscribe).
     */
    fun countByReasonAndCreatedAtGreaterThanEqual(
        reason: EmailSuppression.Reason,
        createdAt: Instant,
    ): Long
}
