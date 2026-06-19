package com.qleex.salons

import com.qleex.common.exception.BusinessRuleException
import com.qleex.common.exception.NotFoundException
import com.qleex.location.GeoFieldValidator
import com.qleex.masters.repository.MasterProfileRepository
import com.qleex.reviews.dto.ReviewDto
import com.qleex.reviews.repository.ReviewRepository
import com.qleex.salons.dto.CreateSalonDto
import com.qleex.salons.dto.SalonDto
import com.qleex.salons.dto.SalonListingDto
import com.qleex.salons.dto.SalonReviewsPageDto
import com.qleex.salons.dto.UpdateSalonDto
import com.qleex.salons.entity.Salon
import com.qleex.salons.repository.SalonRepository
import com.qleex.users.entity.User
import org.springframework.cache.annotation.CacheEvict
import org.springframework.cache.annotation.Cacheable
import org.springframework.data.domain.PageRequest
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Clock
import java.time.Instant
import java.util.UUID

@Service
class SalonService(
    private val salonRepository: SalonRepository,
    private val masterProfileRepository: MasterProfileRepository,
    private val reviewRepository: ReviewRepository,
    private val salonCatalogSearchService: SalonCatalogSearchService,
    private val addressGeocodingService: com.qleex.location.AddressGeocodingService,
    private val clock: Clock,
) {

    fun getSalon(salonId: UUID): SalonDto {
        val salon = salonRepository.findById(salonId)
            .orElseThrow { NotFoundException("Салон не найден") }
        val count = masterProfileRepository.countBySalonId(salonId)
        val avgRating = reviewRepository.averageRatingBySalonId(salonId)
        val reviewCount = reviewRepository.countApprovedBySalonId(salonId)
        return SalonDto.from(salon, count, avgRating, reviewCount)
    }

    /**
     * Active-and-not-finalized lookup. Used by controllers that need the
     * salon entity (share-redirect, export) rather than a DTO. Kept here
     * so controllers don't reach into the repository directly — see the
     * ArchUnit rule in `ArchitectureTest`.
     */
    fun getActiveSalonEntity(salonId: UUID): Salon {
        val salon = salonRepository.findById(salonId)
            .orElseThrow { NotFoundException("Салон не найден") }
        if (!salon.isActive || salon.deletionFinalizedAt != null) {
            throw NotFoundException("Салон не найден")
        }
        return salon
    }

    /** All active, non-deleted salons. Used by CSV export + admin tools. */
    fun listActiveSalonEntities(): List<Salon> =
        salonRepository.findAllByIsActiveTrue(PageRequest.of(0, 5_000)).content
            .filter { it.deletionFinalizedAt == null }

    fun getMySalon(owner: User): SalonDto {
        val salon = salonRepository.findByOwnerId(owner.id!!)
            ?: throw NotFoundException("Салон не найден")
        val count = masterProfileRepository.countBySalonId(salon.id!!)
        return SalonDto.from(salon, count)
    }

    @Transactional
    fun createSalon(owner: User, dto: CreateSalonDto): SalonDto {
        if (salonRepository.findByOwnerId(owner.id!!) != null) {
            throw BusinessRuleException("Салон уже существует для этого пользователя")
        }
        val salon = salonRepository.save(
            Salon(
                name = dto.name,
                owner = owner,
                logoUrl = dto.logoUrl,
                primaryColor = dto.primaryColor ?: "#000000",
                description = dto.description,
            )
        )
        return SalonDto.from(salon, 0)
    }

    @Transactional
    fun updateSalon(owner: User, dto: UpdateSalonDto): SalonDto {
        val salon = salonRepository.findByOwnerId(owner.id!!)
            ?: throw NotFoundException("Салон не найден")

        // Geo-field validation runs before any entity mutation so a bad
        // payload can't leave the salon half-updated. We derive the
        // "effective" address/lat/lng for validation: DTO-provided value
        // if present, else the salon's existing value.
        val effectiveAddress = dto.address ?: salon.address
        val effectiveLat = dto.latitude ?: salon.latitude
        val effectiveLng = dto.longitude ?: salon.longitude
        val effectiveAccessNotes = dto.accessNotes ?: salon.accessNotes
        val dtoTouchesGeo = dto.address != null || dto.latitude != null ||
            dto.longitude != null || dto.accessNotes != null ||
            dto.precisionLevel != null || dto.geoSource != null ||
            dto.landmark != null || dto.confidence != null
        if (dtoTouchesGeo) {
            GeoFieldValidator.validate(
                address = effectiveAddress,
                latitude = effectiveLat,
                longitude = effectiveLng,
                accessNotes = effectiveAccessNotes,
                confidence = dto.confidence ?: salon.confidence,
            )
        }

        val addressBeforeGeo = salon.address
        dto.name?.let { salon.name = it }
        dto.logoUrl?.let { salon.logoUrl = it }
        dto.primaryColor?.let { salon.primaryColor = it }
        dto.description?.let { salon.description = it }
        dto.address?.let { salon.address = it }
        dto.shortAddress?.let { salon.shortAddress = it }
        dto.city?.let { salon.city = it }
        dto.latitude?.let { salon.latitude = it }
        dto.longitude?.let { salon.longitude = it }
        dto.precisionLevel?.let { salon.precisionLevel = it }
        dto.geoSource?.let { salon.geoSource = it }
        dto.accessNotes?.let { salon.accessNotes = it.takeIf { m -> m.isNotEmpty() } }
        dto.landmark?.let { salon.landmark = it }
        dto.fiasId?.let { salon.fiasId = it }
        dto.kladrId?.let { salon.kladrId = it }
        dto.confidence?.let { salon.confidence = it }
        if (dtoTouchesGeo && (dto.latitude != null || dto.longitude != null || dto.geoSource != null)) {
            salon.geoUpdatedAt = Instant.now(clock)
        }
        // Best-effort geocode: typed address with no pin → resolve coords via DaData.
        // Only when the address actually CHANGED this save, so unrelated edits
        // (name/logo/description) never trigger a DaData call or re-spend budget.
        val salonAddr = salon.address?.takeIf { it.isNotBlank() }
        if (salon.latitude == null && salonAddr != null && salon.address != addressBeforeGeo) {
            addressGeocodingService.geocode(salonAddr)?.let { r -> applyGeocodeResult(salon, r) }
        }
        salon.updatedAt = Instant.now(clock)
        salonRepository.save(salon)
        val count = masterProfileRepository.countBySalonId(salon.id!!)
        return SalonDto.from(salon, count)
    }

    /** Stamp a geocode result onto a salon (shared by live save + backfill). */
    private fun applyGeocodeResult(salon: Salon, r: com.qleex.location.GeocodeResult) {
        salon.latitude = r.latitude
        salon.longitude = r.longitude
        salon.geoSource = com.qleex.masters.enums.GeoSource.GEOCODER
        salon.geoUpdatedAt = Instant.now(clock)
        salon.precisionLevel = r.precisionLevel
        r.fiasId?.let { salon.fiasId = it }
        r.kladrId?.let { salon.kladrId = it }
        r.confidence?.let { salon.confidence = it }
    }

    /**
     * Persist a pre-computed geocode result for one salon in its OWN short
     * transaction (DaData HTTP already done OUTSIDE — see GeocodeBackfillService).
     * Idempotent: no-op if coords were set meanwhile. @return true if written.
     */
    @Transactional
    fun applyBackfilledGeocode(salonId: UUID, r: com.qleex.location.GeocodeResult): Boolean {
        val salon = salonRepository.findById(salonId).orElse(null) ?: return false
        if (salon.latitude != null) return false
        applyGeocodeResult(salon, r)
        salon.updatedAt = Instant.now(clock)
        salonRepository.save(salon)
        return true
    }

    /** Evict the public salon-search cache ONCE after a bulk geocode backfill —
     *  mirrors MasterProfileService.evictCatalogCaches (never call per row). */
    @CacheEvict(value = ["public-salons"], allEntries = true)
    fun evictPublicSalonCaches() {}

    @Transactional
    fun inviteMaster(owner: User, masterUserId: UUID) {
        val salon = salonRepository.findByOwnerId(owner.id!!)
            ?: throw NotFoundException("Салон не найден")
        val profile = masterProfileRepository.findByUserId(masterUserId)
            ?: throw NotFoundException("Профиль мастера не найден")
        if (profile.salon != null) {
            throw BusinessRuleException("Мастер уже принадлежит салону")
        }
        profile.salon = salon
        profile.updatedAt = Instant.now(clock)
        masterProfileRepository.save(profile)
    }

    @Transactional
    fun removeMaster(owner: User, masterUserId: UUID) {
        val salon = salonRepository.findByOwnerId(owner.id!!)
            ?: throw NotFoundException("Салон не найден")
        val profile = masterProfileRepository.findByUserId(masterUserId)
            ?: throw NotFoundException("Профиль мастера не найден")
        if (profile.salon?.id != salon.id) {
            throw BusinessRuleException("Мастер не принадлежит этому салону")
        }
        profile.salon = null
        profile.updatedAt = Instant.now(clock)
        masterProfileRepository.save(profile)
    }

    @Cacheable("public-salons", key = "#city + ':' + #q + ':' + #page + ':' + T(java.lang.Math).min(#size, 100)")
    fun listPublicSalons(city: String?, q: String?, page: Int, size: Int): List<SalonListingDto> {
        val cappedSize = size.coerceIn(1, 100)
        return salonCatalogSearchService.search(
            query = q,
            city = city,
            limit = cappedSize,
            offset = page * cappedSize,
        ).items
    }

    fun getSalonReviews(salonId: UUID, page: Int, size: Int): SalonReviewsPageDto {
        salonRepository.findById(salonId)
            .orElseThrow { NotFoundException("Салон не найден") }
        val cappedSize = size.coerceIn(1, 50)
        val reviewsPage = reviewRepository.findApprovedBySalonId(salonId, PageRequest.of(page, cappedSize))
        val avgRating = reviewRepository.averageRatingBySalonId(salonId)
        val totalCount = reviewRepository.countApprovedBySalonId(salonId)
        return SalonReviewsPageDto(
            salonId = salonId,
            avgRating = avgRating,
            reviewCount = totalCount,
            reviews = reviewsPage.content.map { ReviewDto.from(it) },
            page = page,
            totalPages = reviewsPage.totalPages,
        )
    }

    fun resolveOwnerTimezone(owner: User): String {
        val profile = masterProfileRepository.findByUserId(owner.id!!)
        val tz = profile?.timezone ?: "UTC"
        return try { java.time.ZoneId.of(tz); tz } catch (_: Exception) { "UTC" }
    }
}
