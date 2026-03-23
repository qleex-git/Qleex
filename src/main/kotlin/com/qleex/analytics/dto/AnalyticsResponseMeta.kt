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
    val dataAvailableSince: LocalDate? = null,
    val isPartialPeriod: Boolean = false,
) {
    companion object {
        fun from(
            period: AnalyticsPeriod,
            includeComparison: Boolean = true,
            dataAvailableSince: LocalDate? = null,
        ): AnalyticsResponseMeta =
            AnalyticsResponseMeta(
                generatedAt = Instant.now(),
                periodFrom = period.from,
                periodTo = period.to,
                comparisonPeriodFrom = if (includeComparison) period.comparisonFrom else null,
                comparisonPeriodTo = if (includeComparison) period.from.minusDays(1) else null,
                dataAvailableSince = dataAvailableSince,
                isPartialPeriod = dataAvailableSince != null && period.from.isBefore(dataAvailableSince),
            )
    }
}
