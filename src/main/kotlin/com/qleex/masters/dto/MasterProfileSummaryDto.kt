package com.qleex.masters.dto

import com.fasterxml.jackson.annotation.JsonProperty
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
) {
    companion object {
        fun from(
            profile: MasterProfile,
            services: List<MasterServiceDto>,
            averageRating: Double? = null,
            reviewCount: Long = 0,
            isPremium: Boolean = false,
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
        )

        fun from(
            projection: MasterSearchProjection,
            services: List<MasterServiceDto>,
        ) = MasterProfileSummaryDto(
            id = projection.getId(),
            displayName = projection.getDisplayName(),
            avatarUrl = projection.getAvatarUrl(),
            bio = projection.getBio(),
            city = projection.getCity(),
            services = services,
            averageRating = if (projection.getAvgRating() == 0.0) null else projection.getAvgRating(),
            reviewCount = projection.getReviewCount(),
            isPremium = projection.getIsPremium(),
            isFeatured = projection.getIsFeatured(),
            slug = projection.getSlug(),
            salonId = projection.getSalonId(),
            salonName = projection.getSalonName(),
        )
    }
}
