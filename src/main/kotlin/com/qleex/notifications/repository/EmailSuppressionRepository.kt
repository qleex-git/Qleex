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
     * PR-28 §10.4 — per-reason rolling-window growth count for the
     * `notification.email.suppression.growth_rate_1h` gauge (sender-
     * reputation early-warning signal). The query uses the `created_at`
     * column backed by V45's `idx_email_suppression_created_at` —
     * sub-millisecond response regardless of suppression-list size.
     *
     * Per-reason rather than total: lets the dashboard distinguish a
     * HARD_BOUNCE spike (reputation event — domain or IP just got
     * demoted by an inbox provider) from a COMPLAINT spike (content /
     * send-pattern problem — recipients marking us as spam) from a
     * MANUAL spike (operator action — usually a 152-ФЗ batch
     * unsubscribe).
     *
     * Returns Long (not Int) — suppression list can in principle grow
     * past Int.MAX_VALUE during a sustained reputation incident; we
     * never want the gauge to overflow silently.
     *
     * PR-28 review-fix MED-2: an earlier draft also exposed an un-tagged
     * `countByCreatedAtGreaterThanEqual` "for symmetry" — dropped per
     * YAGNI. Spring Data derives queries at startup from method names;
     * an unused method that survives a future entity field rename
     * triggers a PropertyReferenceException at boot for no caller
     * benefit.
     */
    fun countByReasonAndCreatedAtGreaterThanEqual(
        reason: EmailSuppression.Reason,
        createdAt: Instant,
    ): Long
}
