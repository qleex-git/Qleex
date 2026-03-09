package com.qleex.masters.dto

import com.fasterxml.jackson.annotation.JsonProperty
import com.qleex.bookings.buildBadges
import com.qleex.masters.entity.MasterProfile
import com.qleex.masters.repository.MasterSearchProjection
import java.util.UUID

data class MasterProfileSummaryDto(
    val id: UUID,
    val displayName: String,
    val avatarUrl: String?,
    val bio: String?,
    val city: String,
    val services: List<MasterServiceDto>,
    val averageRating: Double?,
    val reviewCount: Long,
    @get:JsonProperty("premium") val isPremium: Boolean,
    @get:JsonProperty("featured") val isFeatured: Boolean,
    val slug: String?,
    val salonId: UUID?,
    val salonName: String?,
    val badges: List<String>,
) {
    companion object {
        fun from(
            profile: MasterProfile,
            services: List<MasterServiceDto>,
            averageRating: Double? = null,
            reviewCount: Long = 0,
            isPremium: Boolean = false,
            hasVerifiedPhone: Boolean = false,
        ) = MasterProfileSummaryDto(
            id = profile.id!!,
            displayName = profile.displayName,
            avatarUrl = profile.avatarUrl,
            bio = profile.bio,
            city = profile.city,
            services = services,
            averageRating = averageRating,
            reviewCount = reviewCount,
            isPremium = isPremium,
            isFeatured = profile.isFeatured,
            slug = profile.slug,
            salonId = profile.salon?.id,
            salonName = profile.salon?.name,
            badges = buildBadges(averageRating, reviewCount, hasVerifiedPhone),
        )

        fun from(
            projection: MasterSearchProjection,
            services: List<MasterServiceDto>,
        ): MasterProfileSummaryDto {
            val avgRating = if (projection.getAvgRating() == 0.0) null else projection.getAvgRating()
            val reviewCount = projection.getReviewCount()
            return MasterProfileSummaryDto(
                id = projection.getId(),
                displayName = projection.getDisplayName(),
                avatarUrl = projection.getAvatarUrl(),
                bio = projection.getBio(),
                city = projection.getCity(),
                services = services,
                averageRating = avgRating,
                reviewCount = reviewCount,
                isPremium = projection.getIsPremium(),
                isFeatured = projection.getIsFeatured(),
                slug = projection.getSlug(),
                salonId = projection.getSalonId(),
                salonName = projection.getSalonName(),
                badges = buildBadges(avgRating, reviewCount),
            )
        }
    }
}
