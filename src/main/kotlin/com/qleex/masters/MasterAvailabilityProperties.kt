package com.qleex.masters

import org.springframework.boot.context.properties.ConfigurationProperties

/**
 * Runtime config for the slot-accurate date/time availability filter on the
 * public masters catalog (Fresha-style "free on date X, in the evening").
 *
 * [enabled] is the kill-switch: OFF by default so the feature dark-launches and
 * can be disabled in prod without a redeploy. When OFF, `GET /public/masters`
 * behaves exactly as before — `availableDate`/`timesOfDay` params are ignored
 * and `availableToday` keeps its legacy "works today" (schedule-level) meaning.
 *
 * Mirrors the [com.qleex.payments.PaymentFlowProperties] /
 * [com.qleex.payments.PaymentsFeatureFlag] idiom. Auto-registered via
 * `@ConfigurationPropertiesScan` on the application class.
 */
@ConfigurationProperties(prefix = "app.feature-flags.masters-availability")
data class MasterAvailabilityProperties(
    /** Master gate for the whole availability-aware catalog path. */
    val enabled: Boolean = false,
    /**
     * Stage-1 candidate cap: the most masters whose real slots Stage 2 will
     * compute per request. A reliability parameter — start conservative, raise
     * after load-testing Stage-2 p95. Results beyond this are not considered;
     * the response carries `truncated = true` so the client never reads a
     * capped set as complete.
     */
    val candidateCap: Int = 200,
    /**
     * Hard wall-clock budget (ms) for Stage-2 slot computation. On exceed, the
     * request degrades to non-availability results with `degraded = true`
     * rather than hanging the public discovery page.
     */
    val stageTwoTimeoutMs: Long = 2500,
    /** Number of bookable slot times returned per master for the card chips. */
    val slotPreviewCount: Int = 6,
)
