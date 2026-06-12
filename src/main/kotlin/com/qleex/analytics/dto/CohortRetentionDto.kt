package com.qleex.analytics.dto

import com.qleex.analytics.PeriodScopedAnalytics

/** Signup-month client retention cohorts (derived from users.created_at — no collection needed). */
data class CohortRetentionDto(
    override val meta: AnalyticsResponseMeta,
    val maxOffset: Int,
    val cohorts: List<CohortRow>,
) : PeriodScopedAnalytics

data class CohortRow(
    val cohortMonth: String,
    val size: Long,
    // retention[k] = % of the cohort with ≥1 booking k months after signup; null = future month.
    val retention: List<Double?>,
)
