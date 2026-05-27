package com.qleex.analytics.health

import com.qleex.analytics.query.AnalyticsQuerySupport
import jakarta.persistence.EntityManager
import org.springframework.stereotype.Component
import java.time.Instant

/**
 * Collects raw operational health facts from DB.
 * Pure queries — no threshold logic, no severity evaluation.
 */
@Component
class HealthFactCollector(em: EntityManager) : AnalyticsQuerySupport(em) {

    data class HealthFacts(
        val stuckCreatingPayments: Long,
        val stuckPendingPayments: Long,
        val stuckAuthorizedPayments: Long,
        val outboxBacklog: Long,
        val outboxOldestMinutes: Double?,
        val unconfirmedStaleBookings: Long,
        val failedDeliveries24h: Long,
        val pendingPayouts: Long,
        val webhookBacklog: Long,
        // Stage-2 §6 closure (mass-revoke anomaly alert): count of
        // `SESSIONS_REVOKED_OTHER` audit rows in the last 15 minutes,
        // grouped + filtered to "burst from one actor". Plan §6 line 187
        // explicitly called for an alert on mass-revoke; previously only
        // the audit row was written with no consumer.
        val sessionsRevokeBurstActors15m: Long,
        // Phase A4 — AuditHashVerifier writes AUDIT_CHAIN_TAMPERED rows on
        // breach detection (weekly cron). Without a consumer the row sat
        // un-alarmed. This fact exposes "any tamper detected in last 7d"
        // through the existing health-alert pipeline → Telegram CRITICAL.
        // 7d matches the verifier cadence: each weekly run renews the
        // alert until ops manually clears the row (or fixes the breach).
        val auditChainTamperedRecent: Long,
    )

    fun collect(): HealthFacts {
        val now = Instant.now()

        return HealthFacts(
            stuckCreatingPayments = queryLong(
                "SELECT COUNT(*) FROM payments WHERE status = 'CREATING' AND created_at < ?1",
                now.minusSeconds(3600),
            ),
            stuckPendingPayments = queryLong(
                "SELECT COUNT(*) FROM payments WHERE status = 'PENDING' AND created_at < ?1",
                now.minusSeconds(86400),
            ),
            stuckAuthorizedPayments = queryLong(
                "SELECT COUNT(*) FROM payments WHERE status = 'AUTHORIZED' AND created_at < ?1",
                now.minusSeconds(604800),
            ),
            outboxBacklog = queryLong(
                "SELECT COUNT(*) FROM outbox_events WHERE processed_at IS NULL",
            ),
            outboxOldestMinutes = queryDoubleOrNull(
                """
                SELECT EXTRACT(EPOCH FROM (NOW() - MIN(created_at))) / 60
                FROM outbox_events WHERE processed_at IS NULL
                """.trimIndent(),
            ),
            unconfirmedStaleBookings = queryLong(
                "SELECT COUNT(*) FROM bookings WHERE status = 'PENDING' AND created_at < ?1",
                now.minusSeconds(7200),
            ),
            failedDeliveries24h = queryLong(
                "SELECT COUNT(*) FROM notification_deliveries WHERE status = 'FAILED' AND failed_at >= ?1",
                now.minusSeconds(86400),
            ),
            pendingPayouts = queryLong(
                "SELECT COUNT(*) FROM payouts WHERE status = 'PENDING'",
            ),
            webhookBacklog = queryLong(
                "SELECT COUNT(*) FROM webhook_events WHERE processed_at IS NULL",
            ),
            // Stage 2 §6 — mass-revoke anomaly. Counts DISTINCT actors who
            // issued ≥ 5 `SESSIONS_REVOKED_OTHER` audit events in the last
            // 15 minutes. Threshold of ≥ 5 keeps a single user clearing
            // their own session list under HEALTHY; a takeover script
            // hitting many accounts in succession crosses to WARNING /
            // CRITICAL via HealthPolicy thresholds.
            sessionsRevokeBurstActors15m = queryLong(
                """
                SELECT COUNT(*) FROM (
                    SELECT actor_id
                    FROM audit_events
                    WHERE action = 'SESSIONS_REVOKED_OTHER'
                      AND created_at >= ?1
                    GROUP BY actor_id
                    HAVING COUNT(*) >= 5
                ) bursts
                """.trimIndent(),
                now.minusSeconds(900),
            ),
            // Phase A4 — feed AuditHashVerifier breach signal into the
            // alert pipeline. Verifier writes AUDIT_CHAIN_TAMPERED rows
            // on every chain-mismatch detection (V25 hash-chain trigger
            // assumes tamper = direct DB write bypassing the app — RLS
            // bypass requires postgres-superuser, so any hit is critical).
            auditChainTamperedRecent = queryLong(
                "SELECT COUNT(*) FROM audit_events WHERE action = 'AUDIT_CHAIN_TAMPERED' AND created_at >= ?1",
                now.minusSeconds(604800),
            ),
        )
    }
}
