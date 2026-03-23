package com.qleex.analytics.dto

import com.qleex.analytics.PeriodScopedAnalytics
import com.qleex.analytics.catalog.SearchReadiness

data class SearchAnalyticsDto(
    override val meta: AnalyticsResponseMeta,
    val topQueries: List<SearchQueryItem>,
    val noResultQueries: List<SearchQueryItem>,
    val totalSearches: Long,
    val ready: Boolean,
    val readinessDetail: SearchReadiness?,
) : PeriodScopedAnalytics

data class SearchQueryItem(val query: String, val count: Long)
