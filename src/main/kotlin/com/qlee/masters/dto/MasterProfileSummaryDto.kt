package com.qlee.masters.dto

import com.qlee.masters.entity.MasterProfile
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
    val isPremium: Boolean,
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
            salonId = profile.salon?.id,
            salonName = profile.salon?.name,
        )
    }
}
