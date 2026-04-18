package com.qleex.salons

import com.qleex.common.exception.BusinessRuleException
import com.qleex.masters.dto.BoundingBox
import com.qleex.salons.dto.SalonListingDto
import com.qleex.salons.dto.SalonSearchResultDto
import com.qleex.salons.repository.SalonRepository
import org.springframework.stereotype.Service

/**
 * Spatial salon search for the catalog map and the "Рядом со мной"
 * section. Orchestrates [SalonRepository.searchSalons] + count, translates
 * between the user-facing `radiusKm` and the storage `radiusMeters`, and
 * enforces the max-result cap so the anonymous endpoint can't be abused
 * as a "list every salon" probe.
 *
 * Privacy note: salon location is always public (salons are businesses,
 * precision defaults to EXACT). The server-side grid-snap in Phase 5
 * applies only to GENERALIZED master profiles.
 */
@Service
class SalonCatalogSearchService(
    private val salonRepository: SalonRepository,
) {
    companion object {
        /** Hard cap. 500 keeps viewport fetches bounded on public API. */
        const val MAX_RESULTS = 500

        /** Allowed sort values — unknown values collapse to DEFAULT. */
        private val ALLOWED_SORTS = setOf("DEFAULT", "DISTANCE", "RATING", "POPULAR", "NEWEST")
    }

    fun search(
        query: String? = null,
        city: String? = null,
        sort: String = "DEFAULT",
        lat: Double? = null,
        lng: Double? = null,
        radiusKm: Int? = null,
        bbox: BoundingBox? = null,
        minRating: Double? = null,
        limit: Int = MAX_RESULTS,
        offset: Int = 0,
    ): SalonSearchResultDto {
        if ((lat == null) != (lng == null))
            throw BusinessRuleException("latitude and longitude must be both set or both null")
        lat?.let { require(it in -90.0..90.0) { "latitude out of range" } }
        lng?.let { require(it in -180.0..180.0) { "longitude out of range" } }
        radiusKm?.let { require(it in 1..100) { "radiusKm must be between 1 and 100" } }
        bbox?.validate()
        if (offset < 0) throw BusinessRuleException("offset must be >= 0")

        val cappedLimit = limit.coerceIn(1, MAX_RESULTS)
        val effectiveSort = if (sort in ALLOWED_SORTS) sort else "DEFAULT"
        // DISTANCE without coords → fall back to DEFAULT (parity with
        // MasterCatalogFilters behaviour).
        val safeSort = if (effectiveSort == "DISTANCE" && lat == null) "DEFAULT" else effectiveSort
        val escapedQuery = query?.let { q ->
            q.trim().takeIf { it.isNotBlank() }?.replace("\\", "\\\\")
                ?.replace("%", "\\%")?.replace("_", "\\_")
        }
        val radiusMeters = if (lat != null) ((radiusKm ?: 10) * 1000) else null

        val projections = salonRepository.searchSalons(
            query = escapedQuery,
            city = city,
            sort = safeSort,
            minRating = minRating,
            lat = lat,
            lng = lng,
            radiusMeters = radiusMeters,
            bboxMinLat = bbox?.minLat,
            bboxMinLng = bbox?.minLng,
            bboxMaxLat = bbox?.maxLat,
            bboxMaxLng = bbox?.maxLng,
            limit = cappedLimit,
            offset = offset,
        )

        val total = salonRepository.countSearchSalons(
            query = escapedQuery,
            city = city,
            minRating = minRating,
            lat = lat,
            lng = lng,
            radiusMeters = radiusMeters,
            bboxMinLat = bbox?.minLat,
            bboxMinLng = bbox?.minLng,
            bboxMaxLat = bbox?.maxLat,
            bboxMaxLng = bbox?.maxLng,
        )

        return SalonSearchResultDto(
            items = projections.map { SalonListingDto.from(it) },
            total = total,
            truncated = total > (offset + projections.size),
        )
    }
}
