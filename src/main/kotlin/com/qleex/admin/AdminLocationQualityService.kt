package com.qleex.admin

import com.qleex.admin.dto.LocationQualityKind
import com.qleex.admin.dto.LocationQualityPageDto
import com.qleex.admin.dto.LocationQualityRowDto
import com.qleex.location.LocationQualityService
import com.qleex.location.LocationSnapshot
import com.qleex.masters.repository.MasterProfileRepository
import com.qleex.salons.repository.SalonRepository
import org.springframework.data.domain.PageRequest
import org.springframework.stereotype.Service

/**
 * Aggregates master + salon location quality scores for the staff dashboard.
 *
 * Pulls active rows from both repositories, computes
 * [LocationQualityService.score] per row, filters by the caller-provided
 * threshold (default 60), and returns the worst-first page.
 *
 * The query is not paginated in the DB — quality score is derived, so we
 * compute it in memory. Both `master_profiles` and `salons` stay well
 * under ~10k rows in foreseeable production; if that grows, add an
 * aggregate column with a periodic recalculation job.
 */
@Service
class AdminLocationQualityService(
    private val masterProfileRepository: MasterProfileRepository,
    private val salonRepository: SalonRepository,
    private val locationQualityService: LocationQualityService,
) {
    companion object {
        const val DEFAULT_THRESHOLD = 60
        const val MAX_PAGE = 500
    }

    fun listLowQuality(
        threshold: Int = DEFAULT_THRESHOLD,
        kind: LocationQualityKind? = null,
        city: String? = null,
        limit: Int = 100,
        offset: Int = 0,
    ): LocationQualityPageDto {
        val cappedLimit = limit.coerceIn(1, MAX_PAGE)
        require(offset >= 0) { "offset must be >= 0" }
        require(threshold in 0..100) { "threshold must be between 0 and 100" }

        val masterRows = if (kind == null || kind == LocationQualityKind.MASTER) {
            masterProfileRepository.findAllByIsActiveTrue(PageRequest.of(0, 5_000)).content
                .filter { city == null || it.city.equals(city, ignoreCase = true) }
                .map { profile ->
                    val score = locationQualityService.score(
                        LocationSnapshot(
                            address = profile.address,
                            shortAddress = profile.shortAddress,
                            landmark = profile.landmark,
                            city = profile.city,
                            latitude = profile.latitude,
                            longitude = profile.longitude,
                            precisionLevel = profile.precisionLevel,
                            geoSource = profile.geoSource,
                            geoUpdatedAt = profile.geoUpdatedAt,
                            confidence = profile.confidence,
                            accessNotes = profile.accessNotes,
                            // displayName null → LocationQualityService skips
                            // the listing-consistency block for individual
                            // masters (they don't appear on Yandex listings).
                            displayName = null,
                            viewerIsOwnerOrStaff = true,
                        ),
                    )
                    LocationQualityRowDto(
                        id = profile.id!!,
                        kind = LocationQualityKind.MASTER,
                        name = profile.displayName,
                        city = profile.city,
                        ownerUserId = profile.user.id!!,
                        score = score.score,
                        breakdown = score.breakdown,
                        arrivalReadiness = score.arrivalReadiness,
                        listingConsistency = score.listingConsistency,
                        suggestions = score.suggestions,
                        precisionLevel = profile.precisionLevel.name,
                        lastUpdatedAt = profile.updatedAt,
                    )
                }
        } else {
            emptyList()
        }

        val salonRows = if (kind == null || kind == LocationQualityKind.SALON) {
            salonRepository.findAllByIsActiveTrue(PageRequest.of(0, 5_000)).content
                .filter { city == null || (it.city?.equals(city, ignoreCase = true) == true) }
                .map { salon ->
                    val score = locationQualityService.score(
                        LocationSnapshot(
                            address = salon.address,
                            shortAddress = salon.shortAddress,
                            landmark = salon.landmark,
                            city = salon.city,
                            latitude = salon.latitude,
                            longitude = salon.longitude,
                            precisionLevel = salon.precisionLevel,
                            geoSource = salon.geoSource,
                            geoUpdatedAt = salon.geoUpdatedAt,
                            confidence = salon.confidence,
                            accessNotes = salon.accessNotes,
                            displayName = salon.name,
                            // phone and hasHours are future — salon entity
                            // doesn't carry those today. Listing consistency
                            // still flags NO_PHONE + NO_HOURS which is OK:
                            // those are real gaps to nudge about.
                            phone = null,
                            hasHours = false,
                            viewerIsOwnerOrStaff = true,
                        ),
                    )
                    LocationQualityRowDto(
                        id = salon.id!!,
                        kind = LocationQualityKind.SALON,
                        name = salon.name,
                        city = salon.city,
                        ownerUserId = salon.owner.id!!,
                        score = score.score,
                        breakdown = score.breakdown,
                        arrivalReadiness = score.arrivalReadiness,
                        listingConsistency = score.listingConsistency,
                        suggestions = score.suggestions,
                        precisionLevel = salon.precisionLevel.name,
                        lastUpdatedAt = salon.updatedAt,
                    )
                }
        } else {
            emptyList()
        }

        val filtered = (masterRows + salonRows)
            .filter { it.score < threshold }
            .sortedBy { it.score }

        val page = filtered.drop(offset).take(cappedLimit)
        val truncated = filtered.size > (offset + page.size)

        return LocationQualityPageDto(
            items = page,
            total = filtered.size.toLong(),
            truncated = truncated,
            threshold = threshold,
        )
    }
}
