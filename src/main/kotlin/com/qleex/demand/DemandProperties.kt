package com.qleex.demand

import org.springframework.boot.context.properties.ConfigurationProperties

/**
 * Tier 2 #10 «Demand heatmap». A read-only booking-density view (day-of-week × hour) so a master sees
 * when demand peaks vs. when they sit empty. Rail-independent (pure booking analytics over their own
 * bookings) and isolated from the finmodel/income analytics. Default OFF — endpoints 404 until
 * `app.demand.enabled=true`.
 */
@ConfigurationProperties(prefix = "app.demand")
data class DemandProperties(
    val enabled: Boolean = false,
)
