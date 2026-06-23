package com.qleex.demand

/** One heatmap bucket. dayOfWeek 1=Mon..7=Sun (ISO), hour 0-23 (master's timezone). */
data class DemandCell(
    val dayOfWeek: Int,
    val hour: Int,
    val count: Int,
)

/**
 * Booking-density heatmap (#10). `cells` lists only buckets that had ≥1 non-cancelled booking in the
 * window (the frontend fills the rest of the grid with 0). `busiest` = the top buckets (raise price /
 * add capacity); `peakDayOfWeek` = the busiest day overall. Empty/quiet slots are read off the grid
 * visually on the frontend.
 */
data class DemandHeatmapDto(
    val windowDays: Int,
    val totalBookings: Int,
    val cells: List<DemandCell>,
    val busiest: List<DemandCell>,
    val peakDayOfWeek: Int?,
)
