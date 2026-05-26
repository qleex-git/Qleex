package com.qleex.notifications.dispatch

import com.qleex.notifications.enums.NotificationChannel
import com.qleex.notifications.enums.NotificationType
import io.micrometer.core.instrument.MeterRegistry
import org.springframework.stereotype.Component

/**
 * Stage 5 — counter-only metering for the dispatch path.
 *
 * Why counter-only (and NOT per-drop audit rows): `audit_events` is the
 * hash-chained, single-writer serialized log (V25/V26). A 100k-recipient
 * marketing campaign with 30% quiet-hours adoption would emit 30k rows
 * through the seq_num chain — table bloat + throughput cliff on the very
 * night when volume is highest. Counters absorb that volume bounded
 * (3 reasons × 4 channels × ~17 types ≈ 200 series).
 *
 * Reserved audit rows for forensic / security events would be added
 * narrowly if a hypothetical near-floor drop ever becomes a concern;
 * routine suppression is metered here.
 */
@Component
class NotificationSuppressionMetrics(
    private val meterRegistry: MeterRegistry,
) {

    enum class DropReason { CHANNEL_OFF, CATEGORY_OPT_OUT, QUIET_HOURS }

    fun recordDrop(reason: DropReason, channel: NotificationChannel, type: NotificationType) {
        meterRegistry.counter(
            METRIC_DROPPED,
            "reason", reason.name,
            "channel", channel.name,
            "type", type.name,
        ).increment()
    }

    fun recordPassed(channel: NotificationChannel, type: NotificationType) {
        recordPassedByLabel(channel, type.name)
    }

    // Label-overloads for callers that don't hold a NotificationType
    // (e.g. BookingEmailSmsNotificationHandler uses DomainEventType.name).
    // Same metric names; the `type` tag carries the label as-is.

    fun recordDropByLabel(reason: DropReason, channel: NotificationChannel, typeLabel: String) {
        meterRegistry.counter(
            METRIC_DROPPED,
            "reason", reason.name,
            "channel", channel.name,
            "type", typeLabel,
        ).increment()
    }

    fun recordPassedByLabel(channel: NotificationChannel, typeLabel: String) {
        meterRegistry.counter(
            METRIC_PASSED,
            "channel", channel.name,
            "type", typeLabel,
        ).increment()
    }

    companion object {
        const val METRIC_DROPPED = "notification.suppression.dropped"
        const val METRIC_PASSED = "notification.dispatch.passed"
    }
}
