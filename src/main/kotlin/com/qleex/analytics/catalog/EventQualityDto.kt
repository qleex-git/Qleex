package com.qleex.analytics.catalog

data class EventQualityDto(
    val totalEvents: Long,
    val globalUnknownRate: Double,
    val perEvent: List<EventQualityItem>,
    val perCategory: List<CategoryQuality>,
    val searchReadiness: SearchReadiness,
)

data class EventQualityItem(
    val name: String,
    val version: Int,
    val category: String,
    val lifecycle: String,
    val observedCount: Long,
    val missingPropCount: Long,
    val missingPropRate: Double,
)

data class CategoryQuality(
    val category: String,
    val defined: Int,
    val observed: Int,
    val coverageRate: Double,
    val missingPropRate: Double,
)

data class SearchReadiness(
    val ready: Boolean,
    val requiredEventsPresent: Boolean,
    val maxMissingPropRate: Double,
    val searchCategoryCoverage: Double,
)
