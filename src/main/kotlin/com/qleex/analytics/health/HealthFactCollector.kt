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
        )
    }
}
