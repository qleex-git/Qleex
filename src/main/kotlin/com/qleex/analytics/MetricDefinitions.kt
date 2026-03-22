package com.qleex.analytics

/**
 * Canonical metric definitions for the analytics platform.
 * All analytics queries MUST use these definitions for consistency.
 *
 * Three data classes (never mix):
 * - Business analytics: booking, client, revenue, funnel — source: DB facts (immutable)
 * - Operational analytics: stuck payments, SLA, outbox — source: current DB state (real-time)
 * - Runtime telemetry: Micrometer counters — source: process metrics (reset on restart)
 */
object MetricDefinitions {

    // --- Revenue ---
    // GMV = sum of captured_amount_kopecks WHERE captured_at is in period
    // NOT created_at, NOT amount_kopecks (which is the intended amount, not actual capture)
    const val GMV_COLUMN = "captured_amount_kopecks"
    const val GMV_TIMESTAMP = "captured_at"

    // Refunds attributed to period of refund (updated_at when status becomes REFUNDED), not capture
    const val REFUND_TIMESTAMP = "updated_at"

    // Platform fee and master payout derived from payment at capture time
    const val PLATFORM_FEE_COLUMN = "platform_fee_kopecks"
    const val MASTER_PAYOUT_COLUMN = "master_payout_kopecks"

    // --- Booking Completion ---
    // Completion rate excludes client-initiated cancellations from denominator
    // completionRate = COMPLETED / (total - clientCancelled)
    // This prevents client no-shows from penalizing platform metrics
    const val COMPLETION_EXCLUDES_CLIENT_CANCEL = true

    // --- Client Metrics ---
    // Repeat client = lifetime metric: clients with ≥2 COMPLETED / clients with ≥1 COMPLETED
    // Not period-scoped — a client who completed once in 2024 and once in 2025 is repeat
    const val REPEAT_CLIENT_MIN_BOOKINGS = 2

    // Churn = active in previous period, inactive in current (equal-length periods required)

    // --- Onboarding Funnel ---
    // Cohort-based: only masters registered in period, monotonically decreasing stages
    // Stages: registered → profile_created → first_service → first_booking_received → first_completed

    // --- Notification Analytics ---
    // Source: notification_deliveries table (V52), NOT Micrometer counters
    // Channel: EMAIL, SMS, PUSH, CHAT

    // --- Top-N Queries ---
    // Stable tie-breaking: ORDER BY metric DESC, id ASC
    const val DEFAULT_TOP_N = 20
}
