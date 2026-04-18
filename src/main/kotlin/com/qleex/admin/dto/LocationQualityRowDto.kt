package com.qleex.admin.dto

import com.qleex.location.ArrivalReadiness
import com.qleex.location.ListingConsistency
import com.qleex.location.LocationQualityBreakdown
import com.qleex.location.QualitySuggestion
import java.time.Instant
import java.util.UUID

/**
 * One row in the `/admin/location-quality` dashboard. Kind MASTER or SALON
 * so staff can filter and drill down per-profile.
 *
 * `listingConsistency` is populated only for salons (public businesses).
 * Private masters don't have a Yandex/2GIS/Google listing grade.
 */
data class LocationQualityRowDto(
    val id: UUID,
    val kind: LocationQualityKind,
    val name: String,
    val city: String?,
    val ownerUserId: UUID,
    val score: Int,
    val breakdown: LocationQualityBreakdown,
    val arrivalReadiness: ArrivalReadiness,
    val listingConsistency: ListingConsistency?,
    val suggestions: List<QualitySuggestion>,
    val precisionLevel: String,
    val lastUpdatedAt: Instant?,
)

enum class LocationQualityKind { MASTER, SALON }

/**
 * Paginated result. `truncated` mirrors the salon-search contract — when
 * total exceeds the page cap, UI shows "N more below threshold" hint.
 */
data class LocationQualityPageDto(
    val items: List<LocationQualityRowDto>,
    val total: Long,
    val truncated: Boolean,
    val threshold: Int,
)
