package com.qleex.masters.dto

import com.fasterxml.jackson.annotation.JsonInclude
import com.fasterxml.jackson.annotation.JsonProperty
import com.qleex.masters.MasterBadgeService
import com.qleex.masters.entity.MasterProfile
import com.qleex.masters.repository.MasterSearchProjection
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

data class MasterProfileSummaryDto(
    val id: UUID,
    val displayName: String,
    val avatarUrl: String?,
    val bio: String?,
    val city: String,
    val cityId: String? = null,
    val services: List<MasterServiceDto>,
    val averageRating: Double?,
    val reviewCount: Long,
    @get:JsonProperty("featured") val isFeatured: Boolean,
    val slug: String?,
    val salonId: UUID?,
    val salonName: String?,
    val badges: List<String>,
    val onVacation: Boolean = false,
    val favoritesCount: Int = 0,
    val nextSlotAt: Instant? = null,
    // Availability-mode only (GET /public/masters/availability). Omitted from
    // JSON when absent so the plain catalog list stays byte-identical.
    /** First free slot on the requested date within the selected time-of-day windows. */
    @get:JsonInclude(JsonInclude.Include.NON_NULL) val earliestSlotAt: Instant? = null,
    /** First N bookable slot start-times on the requested date (for card chips). */
    @get:JsonInclude(JsonInclude.Include.NON_EMPTY) val availableSlotsPreview: List<Instant> = emptyList(),
    val timezone: String? = null,
    val latitude: Double? = null,
    val longitude: Double? = null,
    val precisionLevel: String = "EXACT",
    val shortAddress: String? = null,
    val landmark: String? = null,
    val distanceKm: Double? = null,
    val avgResponseMinutes: Double? = null,
    /** Chat-reply responsiveness — null until enough samples (honest badge). */
    val chatResponseMinutes: Double? = null,
    val lastActiveAt: Instant? = null,
    val createdAt: Instant? = null,
    val profileType: String = "INDIVIDUAL",
    /** Year the master started working — the card shows max(0, currentYear - workingSince). */
    val workingSince: Int? = null,
    /** COMPLETED visits in the trailing 30 days — powers the "N записей за месяц" chip. */
    val bookingsLast30d: Int = 0,
    /** Tiered-search rank (q+category chip mode): 1 = service-name match in the
     *  selected city, 2 = same-city category match, 3 = other-city match.
     *  Null outside tiered mode — omitted from JSON, so the plain catalog
     *  payload stays byte-identical. */
    @get:JsonInclude(JsonInclude.Include.NON_NULL) val matchTier: Int? = null,
    /** Up to a few public portfolio image URLs (display size) for the mobile card
     *  carousel. Empty — and omitted from JSON (NON_EMPTY) so portfolio-less
     *  payloads stay byte-identical — when the master has no public photos; the
     *  card then renders the gradient "Фото скоро появятся" placeholder. */
    @get:JsonInclude(JsonInclude.Include.NON_EMPTY) val portfolioPreview: List<String> = emptyList(),
) {
    companion object {
        fun from(
            profile: MasterProfile,
            services: List<MasterServiceDto>,
            averageRating: Double? = null,
            reviewCount: Long = 0,
            hasVerifiedPhone: Boolean = false,
            onVacation: Boolean = false,
            favoritesCount: Int = 0,
            nextSlotAt: Instant? = null,
            portfolioPreview: List<String> = emptyList(),
        ) = MasterProfileSummaryDto(
            id = profile.id!!,
            displayName = profile.displayName,
            avatarUrl = profile.avatarUrl,
            bio = profile.bio,
            city = profile.city,
            services = services,
            averageRating = averageRating,
            reviewCount = reviewCount,
            isFeatured = profile.isFeatured,
            slug = profile.slug,
            salonId = profile.salon?.id,
            salonName = profile.salon?.name,
            badges = MasterBadgeService.buildBadges(averageRating, reviewCount, hasVerifiedPhone, favoritesCount, innVerified = profile.innVerifiedAt != null),
            onVacation = onVacation,
            favoritesCount = favoritesCount,
            nextSlotAt = nextSlotAt,
            timezone = profile.timezone,
            latitude = profile.latitude,
            longitude = profile.longitude,
            precisionLevel = profile.precisionLevel.name,
            shortAddress = profile.shortAddress,
            landmark = profile.landmark,
            chatResponseMinutes = gatedChatResponse(profile.chatResponseAvgMinutes, profile.chatResponseCount),
            createdAt = profile.createdAt,
            profileType = profile.profileType.name,
            workingSince = profile.workingSince,
            bookingsLast30d = profile.bookings30dCount,
            portfolioPreview = portfolioPreview,
        )

        /**
         * Build summary from a [MasterSearchProjection].
         *
         * `viewerIsOwnerOfRow` lets the catalog apply privacy-aware masking
         * on a per-row basis: when the projection is GENERALIZED and the
         * caller is not the owner, `latitude`/`longitude` are snapped to
         * ~300m and `shortAddress` is set to the stored landmark (falling
         * back to city). `distanceKm` stays computed from the EXACT
         * coordinates — exact-distance is OK, exact-address is not.
         */
        fun from(
            projection: MasterSearchProjection,
            services: List<MasterServiceDto>,
            today: LocalDate,
            nextSlotAt: Instant? = null,
            distanceKm: Double? = null,
            viewerIsOwnerOfRow: Boolean = false,
            landmarkFromServer: String? = null,
            earliestSlotAt: Instant? = null,
            availableSlotsPreview: List<Instant> = emptyList(),
            portfolioPreview: List<String> = emptyList(),
        ): MasterProfileSummaryDto {
            val avgRating = if (projection.getAvgRating() == 0.0) null else projection.getAvgRating()
            val reviewCount = projection.getReviewCount()
            val vs = projection.getVacationStart()
            val ve = projection.getVacationEnd()
            val vacationNow = vs != null && ve != null && !today.isBefore(vs) && !today.isAfter(ve)
            val favCount = projection.getFavoritesCount()

            val precision = projection.getPrecisionLevel() ?: "EXACT"
            val shouldMask = !viewerIsOwnerOfRow && precision == "GENERALIZED"
            val landmarkResolved = landmarkFromServer
                ?: projection.getShortAddress()?.takeIf { it.isNotBlank() }
            val lat = projection.getLatitude()
            val lng = projection.getLongitude()

            return MasterProfileSummaryDto(
                id = projection.getId(),
                displayName = projection.getDisplayName(),
                avatarUrl = projection.getAvatarUrl(),
                bio = projection.getBio(),
                city = projection.getCity(),
                services = services,
                averageRating = avgRating,
                reviewCount = reviewCount,
                isFeatured = projection.getIsFeatured(),
                slug = projection.getSlug(),
                salonId = projection.getSalonId(),
                salonName = projection.getSalonName(),
                badges = MasterBadgeService.buildBadges(avgRating, reviewCount, favoritesCount = favCount, innVerified = projection.getInnVerified()),
                onVacation = vacationNow,
                favoritesCount = favCount,
                nextSlotAt = nextSlotAt,
                earliestSlotAt = earliestSlotAt,
                availableSlotsPreview = availableSlotsPreview,
                timezone = projection.getTimezone(),
                latitude = if (shouldMask) lat?.let(com.qleex.location.MasterPrivacyProjection::snap) else lat,
                longitude = if (shouldMask) lng?.let(com.qleex.location.MasterPrivacyProjection::snap) else lng,
                precisionLevel = precision,
                shortAddress = if (shouldMask) landmarkResolved else projection.getShortAddress(),
                landmark = landmarkResolved,
                distanceKm = distanceKm,
                avgResponseMinutes = projection.getAvgResponseMinutes(),
                chatResponseMinutes = gatedChatResponse(projection.getChatResponseAvgMinutes(), projection.getChatResponseCount()),
                lastActiveAt = projection.getLastActiveAt(),
                createdAt = projection.getCreatedAt(),
                profileType = projection.getProfileType(),
                workingSince = projection.getWorkingSince(),
                bookingsLast30d = projection.getBookings30dCount(),
                matchTier = projection.getMatchTier().takeIf { it > 0 },
                portfolioPreview = portfolioPreview,
            )
        }

        fun metersToKm(meters: Double?): Double? {
            if (meters == null) return null
            return Math.round(meters / 100.0) / 10.0
        }

        /** Max portfolio photos surfaced on a catalog/favorites card carousel.
         *  Lives on the DTO (the artifact both producers build) so the catalog
         *  and favorites services share one source of truth. */
        const val CARD_PORTFOLIO_PREVIEW_LIMIT: Int = 8

        /** Min chat replies before the responsiveness badge is honest enough to show. */
        const val MIN_CHAT_RESPONSE_SAMPLES = 5

        /** Gate the public chat-response value behind a minimum sample size. */
        fun gatedChatResponse(avg: Double?, count: Int?): Double? =
            if (avg != null && (count ?: 0) >= MIN_CHAT_RESPONSE_SAMPLES) avg else null
    }
}
