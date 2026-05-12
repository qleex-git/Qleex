package com.qleex.masters

import com.qleex.bookings.NextSlotService
import com.qleex.common.exception.NotFoundException
import com.qleex.location.LandmarkService
import com.qleex.location.MasterPrivacyProjection
import com.qleex.masters.dto.MasterCatalogFilters
import com.qleex.masters.dto.MasterProfileDto
import com.qleex.masters.dto.MasterProfileSummaryDto
import com.qleex.masters.dto.MasterServiceDto
import com.qleex.masters.dto.ServiceVariantDto
import com.qleex.masters.entity.MasterProfile
import com.qleex.masters.repository.MasterProfileRepository
import com.qleex.masters.repository.MasterServiceRepository
import com.qleex.masters.repository.MasterSlugHistoryRepository
import com.qleex.masters.repository.ServiceVariantRepository
import com.qleex.users.enums.UserStatus
import org.springframework.cache.annotation.Cacheable
import org.springframework.stereotype.Service
import java.time.Clock
import java.time.LocalDate
import java.util.UUID

/**
 * Public, read-only master catalog: search, listing, profile by ID/slug.
 *
 * All methods are safe for unauthenticated callers.
 */
@Service
class MasterCatalogService(
    private val masterProfileRepository: MasterProfileRepository,
    private val masterServiceRepository: MasterServiceRepository,
    private val serviceVariantRepository: ServiceVariantRepository,
    private val nextSlotService: NextSlotService,
    private val intakeFormRepository: com.qleex.intake.repository.IntakeFormRepository,
    private val slugHistoryRepository: MasterSlugHistoryRepository,
    private val masterProfileService: MasterProfileService,
    private val landmarkService: LandmarkService,
    private val clock: Clock,
) {
    companion object {
        const val SEARCH_MAX_RESULTS: Int = 200
    }

    fun countActiveMastersInCity(cityName: String): Long =
        masterProfileRepository.countByIsActiveTrueAndCityIgnoreCase(cityName)

    /**
     * Public catalog listing. Privacy: per-row, if the viewer is not the
     * owner and the row is GENERALIZED, coordinates are snapped to ~300m
     * and `shortAddress` falls back to landmark/city. `distanceKm` is
     * always computed from exact coords (anonymous distance is OK, exact
     * address is not — Airbnb pattern).
     *
     * Cache is keyed by filters only (not viewer) because the *anonymous*
     * projection is identical for every non-owner. Owners rarely open the
     * public catalog to find themselves; if they do, they see their own
     * unmasked row because `viewerIsOwnerOfRow = user.id == row.userId`
     * short-circuits the cached masking decision in the DTO builder —
     * the cache stores the raw [MasterSearchProjection]-derived data and
     * the per-row `viewerIsOwner` check runs outside the cache boundary.
     *
     * Note: the cache intentionally stores the *masked* DTO today, so
     * owners calling `/api/v1/public/masters` see the anonymous view of
     * themselves. Owners reviewing their own catalog presence should use
     * the authenticated surfaces. Moving to per-viewer cache keys would
     * blow out Redis; treat this as a deliberate trade-off.
     */
    @Cacheable("masters-list", key = "T(String).valueOf(#filters.q ?: '') + ':' + #filters.sort.name() + ':' + T(String).valueOf(#filters.city ?: 'all') + ':' + T(String).valueOf(#filters.salonId ?: 'none') + ':' + T(String).valueOf(#filters.category?.name() ?: 'all') + ':' + T(String).valueOf(#filters.priceMinKopecks ?: 'none') + ':' + T(String).valueOf(#filters.priceMaxKopecks ?: 'none') + ':' + T(String).valueOf(#filters.minRating ?: 'none') + ':' + #filters.availableToday + ':' + T(String).valueOf(#filters.today ?: 'none') + ':' + T(String).valueOf(#filters.latitude != null ? T(Math).round(#filters.latitude * 1000) : 'none') + ':' + T(String).valueOf(#filters.longitude != null ? T(Math).round(#filters.longitude * 1000) : 'none') + ':' + T(String).valueOf(#filters.radiusKm ?: 'none')")
    fun listMasters(
        filters: MasterCatalogFilters,
        limit: Int = SEARCH_MAX_RESULTS,
    ): List<MasterProfileSummaryDto> {
        val radiusMeters = if (filters.latitude != null) ((filters.radiusKm ?: 10) * 1000) else null
        // Escape ILIKE wildcards so a user query of "%" or "_" does not become a
        // SQL-level wildcard causing full-table scans or overly broad matches.
        // Escape char is `!` (matches repository's ESCAPE '!' clauses). Backslash
        // was the conventional pick but breaks ktlint's Kotlin parser on the
        // triple-quoted @Query SQL — `!` is semantically identical and rare in
        // master display names. Order matters: escape `!` FIRST to avoid
        // double-escaping a user's literal `!`.
        val escapedQuery = filters.q?.let { q ->
            q.replace("!", "!!").replace("%", "!%").replace("_", "!_")
        }
        val projections = masterProfileRepository.searchMasters(
            query = escapedQuery,
            city = filters.city,
            salonId = filters.salonId,
            sort = filters.sort.name,
            category = filters.category?.name,
            priceMinKopecks = filters.priceMinKopecks,
            priceMaxKopecks = filters.priceMaxKopecks,
            minRating = filters.minRating,
            availableToday = filters.availableToday,
            today = filters.today,
            todayDow = filters.todayDow,
            lat = filters.latitude,
            lng = filters.longitude,
            radiusMeters = radiusMeters,
            bboxMinLat = filters.bbox?.minLat,
            bboxMinLng = filters.bbox?.minLng,
            bboxMaxLat = filters.bbox?.maxLat,
            bboxMaxLng = filters.bbox?.maxLng,
            limit = limit,
        )

        val masterIds = projections.map { it.getId() }
        val serviceEntitiesByMaster = if (masterIds.isNotEmpty()) {
            masterServiceRepository.findAllByMasterIdInAndIsActiveTrue(masterIds)
                .groupBy { it.master.id!! }
        } else {
            emptyMap()
        }

        val allServiceIds = serviceEntitiesByMaster.values.flatMap { svcs -> svcs.map { it.id!! } }
        val variantEntitiesByServiceId = if (allServiceIds.isNotEmpty()) {
            serviceVariantRepository.findAllByServiceIdInAndIsActiveTrue(allServiceIds)
                .groupBy { it.service.id!! }
        } else {
            emptyMap()
        }

        val intakeFormServiceIds = if (allServiceIds.isNotEmpty()) {
            intakeFormRepository.findAllByServiceIdInAndIsActiveTrue(allServiceIds)
                .map { it.service.id!! }.toSet()
        } else {
            emptySet()
        }

        val serviceDtosByMaster = serviceEntitiesByMaster
            .mapValues { (_, services) ->
                services.sortedWith(compareBy({ it.sortOrder }, { it.name }))
                    .map { s ->
                        val variants = variantEntitiesByServiceId[s.id]
                            ?.sortedBy { it.sortOrder }
                            ?.map { ServiceVariantDto.from(it) } ?: emptyList()
                        MasterServiceDto.from(s, variants, hasIntakeForm = s.id in intakeFormServiceIds)
                    }
            }

        // Batch next-slot enrichment
        val nextSlots = if (masterIds.isNotEmpty()) {
            nextSlotService.findNextSlotBatch(
                masterIds = masterIds,
                servicesByMaster = serviceEntitiesByMaster,
                timezones = projections.associate { it.getId() to it.getTimezone() },
                vacations = projections.associate {
                    it.getId() to (it.getVacationStart() to it.getVacationEnd())
                },
                buffers = projections.associate { it.getId() to it.getBufferMinutes() },
            )
        } else {
            emptyMap()
        }

        val today = LocalDate.now(clock)
        return projections.map { projection ->
            MasterProfileSummaryDto.from(
                projection,
                serviceDtosByMaster[projection.getId()] ?: emptyList(),
                today,
                nextSlotAt = nextSlots[projection.getId()],
                distanceKm = MasterProfileSummaryDto.metersToKm(projection.getDistanceMeters()),
                // Public catalog is cached per-filters, not per-viewer, so
                // every row is masked as if the caller is anonymous. Owner
                // discovery of their own row goes through authenticated
                // surfaces (`/api/v1/app/masters/me`).
                viewerIsOwnerOfRow = false,
                landmarkFromServer = projection.getLandmark(),
            )
        }
    }

    /**
     * Public master profile.
     *
     * Privacy: apply [MasterPrivacyProjection] so GENERALIZED individuals
     * ship a grid-snapped pin + landmark + null address. The cache is
     * keyed by masterId alone — the masked view is the same for all
     * anonymous viewers, and authenticated owners read their exact
     * profile via `/api/v1/app/masters/me`, which bypasses this method.
     */
    @Cacheable("master-profile", key = "#masterId")
    fun getMasterProfile(masterId: UUID): MasterProfileDto {
        val profile = masterProfileRepository.findById(masterId)
            .orElseThrow { NotFoundException("Мастер не найден") }
        if (!isMasterPubliclyVisible(profile)) throw NotFoundException("Мастер не найден")
        val locationOverride = MasterPrivacyProjection.maskedProjection(
            profile = profile,
            viewerUserId = null, // cached public surface = always anonymous
            landmarkFallback = { lat, lng -> landmarkService.describeByLandmark(lat, lng) },
        )
        return masterProfileService.buildProfileDto(
            profile,
            filterRejected = true,
            locationOverride = locationOverride,
        )
    }

    sealed class SlugLookupResult {
        data class Found(val dto: MasterProfileDto) : SlugLookupResult()
        data class Redirect(val newSlug: String) : SlugLookupResult()
    }

    @Cacheable("master-profile-slug", key = "#slug")
    fun getBySlug(slug: String): SlugLookupResult {
        val profile = masterProfileRepository.findBySlug(slug)
        if (profile != null) {
            if (!isMasterPubliclyVisible(profile)) throw NotFoundException("Мастер не найден")
            val locationOverride = MasterPrivacyProjection.maskedProjection(
                profile = profile,
                viewerUserId = null,
                landmarkFallback = { lat, lng -> landmarkService.describeByLandmark(lat, lng) },
            )
            return SlugLookupResult.Found(
                masterProfileService.buildProfileDto(
                    profile,
                    filterRejected = true,
                    locationOverride = locationOverride,
                ),
            )
        }
        val history = slugHistoryRepository.findBySlugAndActiveTrue(slug)
        if (history != null && history.replacedBy != null) {
            val master = history.master
            if (!isMasterPubliclyVisible(master)) throw NotFoundException("Мастер не найден")
            return SlugLookupResult.Redirect(history.replacedBy)
        }
        throw NotFoundException("Мастер не найден")
    }

    private fun isMasterPubliclyVisible(profile: MasterProfile): Boolean =
        profile.isActive &&
            profile.user.status == UserStatus.ACTIVE &&
            // V41 — masters who haven't completed signup wizard (no declared
            // tax status) are hidden from public catalog. Clients must not
            // be able to book a master whose НПД/ИП/ООО status is unknown
            // because ЗоЗПП ст.10 requires pre-purchase disclosure of the
            // service-provider's identity and tax status.
            profile.taxStatus != com.qleex.masters.enums.TaxStatus.NOT_SET
}
