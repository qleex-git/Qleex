package com.qleex.analytics

import com.qleex.analytics.dto.AnalyticsResponseMeta

/** Contract: every period-scoped analytics response MUST include meta. */
interface PeriodScopedAnalytics {
    val meta: AnalyticsResponseMeta
}
