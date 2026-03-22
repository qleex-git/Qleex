package com.qleex.analytics.dto

import com.qleex.analytics.AnalyticsPeriod
import java.time.Instant
import java.time.LocalDate

data class AnalyticsResponseMeta(
    val generatedAt: Instant,
    val periodFrom: LocalDate,
    val periodTo: LocalDate,
    val comparisonPeriodFrom: LocalDate?,
    val comparisonPeriodTo: LocalDate?,
) {
    companion object {
        fun from(period: AnalyticsPeriod, includeComparison: Boolean = true): AnalyticsResponseMeta =
            AnalyticsResponseMeta(
                generatedAt = Instant.now(),
                periodFrom = period.from,
                periodTo = period.to,
                comparisonPeriodFrom = if (includeComparison) period.comparisonFrom else null,
                comparisonPeriodTo = if (includeComparison) period.from.minusDays(1) else null,
            )
    }
}
