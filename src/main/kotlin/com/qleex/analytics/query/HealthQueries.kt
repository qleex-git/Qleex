package com.qleex.analytics.query

import com.qleex.analytics.dto.*
import jakarta.persistence.EntityManager
import org.springframework.stereotype.Component
import java.time.Instant

@Component
class HealthQueries(em: EntityManager) : AnalyticsQuerySupport(em) {

    fun getOperationalHealth(): OperationalHealthDto {
        val now = Instant.now()

        // Stuck payments: CREATING > 1h, PENDING > 24h, AUTHORIZED > 7d
        val stuckCreating = queryLong(
            "SELECT COUNT(*) FROM payments WHERE status = 'CREATING' AND created_at < ?1",
            now.minusSeconds(3600),
        )
        val stuckPending = queryLong(
            "SELECT COUNT(*) FROM payments WHERE status = 'PENDING' AND created_at < ?1",
            now.minusSeconds(86400),
        )
        val stuckAuthorized = queryLong(
            "SELECT COUNT(*) FROM payments WHERE status = 'AUTHORIZED' AND created_at < ?1",
            now.minusSeconds(604800),
        )

        // Outbox backlog
        val outboxPending = queryLong(
            "SELECT COUNT(*) FROM outbox_events WHERE processed_at IS NULL",
        )
        val outboxOldest = queryDoubleOrNull(
            """
            SELECT EXTRACT(EPOCH FROM (NOW() - MIN(created_at))) / 60
            FROM outbox_events WHERE processed_at IS NULL
            """.trimIndent(),
        )

        // Pending bookings without confirmation > 2h
        val unconfirmedStale = queryLong(
            "SELECT COUNT(*) FROM bookings WHERE status = 'PENDING' AND created_at < ?1",
            now.minusSeconds(7200),
        )

        // Failed notification deliveries (last 24h)
        val failedDeliveries24h = queryLong(
            "SELECT COUNT(*) FROM notification_deliveries WHERE status = 'FAILED' AND failed_at >= ?1",
            now.minusSeconds(86400),
        )

        // Pending payouts
        val pendingPayouts = queryLong(
            "SELECT COUNT(*) FROM payouts WHERE status = 'PENDING'",
        )

        // Webhook backlog
        val webhookPending = queryLong(
            "SELECT COUNT(*) FROM webhook_events WHERE processed_at IS NULL",
        )

        val indicators = listOf(
            HealthIndicator("stuck_creating_payments", stuckCreating, threshold = 5, severity = severity(stuckCreating, 5, 20)),
            HealthIndicator("stuck_pending_payments", stuckPending, threshold = 3, severity = severity(stuckPending, 3, 10)),
            HealthIndicator("stuck_authorized_payments", stuckAuthorized, threshold = 2, severity = severity(stuckAuthorized, 2, 5)),
            HealthIndicator("outbox_backlog", outboxPending, threshold = 100, severity = severity(outboxPending, 100, 500)),
            HealthIndicator("unconfirmed_stale_bookings", unconfirmedStale, threshold = 10, severity = severity(unconfirmedStale, 10, 50)),
            HealthIndicator("failed_deliveries_24h", failedDeliveries24h, threshold = 50, severity = severity(failedDeliveries24h, 50, 200)),
            HealthIndicator("pending_payouts", pendingPayouts, threshold = 20, severity = severity(pendingPayouts, 20, 100)),
            HealthIndicator("webhook_backlog", webhookPending, threshold = 50, severity = severity(webhookPending, 50, 200)),
        )

        val overallStatus = when {
            indicators.any { it.severity == "critical" } -> "critical"
            indicators.any { it.severity == "warning" } -> "warning"
            else -> "healthy"
        }

        return OperationalHealthDto(
            status = overallStatus,
            indicators = indicators,
            outboxOldestMinutes = outboxOldest,
            generatedAt = Instant.now(),
        )
    }

    private fun severity(value: Long, warnThreshold: Long, critThreshold: Long): String = when {
        value >= critThreshold -> "critical"
        value >= warnThreshold -> "warning"
        else -> "healthy"
    }
}
