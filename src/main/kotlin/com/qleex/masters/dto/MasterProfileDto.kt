package com.qleex.masters.dto

import com.fasterxml.jackson.annotation.JsonProperty
import com.qleex.masters.MasterBadgeService
import com.qleex.masters.entity.MasterProfile
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

data class MasterProfileDto(
    val id: UUID,
    val userId: UUID,
    val displayName: String,
    val avatarUrl: String?,
    val bio: String?,
    val city: String,
    @get:JsonProperty("active") val isActive: Boolean,
    val cancellationWindowHours: Int,
    val timezone: String,
    val services: List<MasterServiceDto>,
    val schedule: List<MasterScheduleDto>,
    val portfolio: List<PortfolioPhotoDto>,
    val averageRating: Double?,
    val reviewCount: Long,
    @get:JsonProperty("premium") val isPremium: Boolean,
    val slug: String?,
    val createdAt: Instant,
    val badges: List<String>,
    val profileCompleteness: Int = 0,
    val trust: MasterTrustDto? = null,
    val bufferMinutes: Int = 0,
    val vacationStart: LocalDate? = null,
    val vacationEnd: LocalDate? = null,
    val onVacation: Boolean = false,
    val favoritesCount: Int = 0,
    val address: String? = null,
    val latitude: Double? = null,
    val longitude: Double? = null,
) {
    companion object {
        fun from(
            profile: MasterProfile,
            services: List<MasterServiceDto>,
            schedule: List<MasterScheduleDto>,
            portfolio: List<PortfolioPhotoDto>,
            averageRating: Double? = null,
            reviewCount: Long = 0,
            isPremium: Boolean = false,
            hasVerifiedPhone: Boolean = false,
            trust: MasterTrustDto? = null,
            profileCompleteness: Int = 0,
            onVacation: Boolean = false,
            favoritesCount: Int = 0,
        ) = MasterProfileDto(
            id = profile.id!!,
            userId = profile.user.id!!,
            displayName = profile.displayName,
            avatarUrl = profile.avatarUrl,
            bio = profile.bio,
            city = profile.city,
            isActive = profile.isActive,
            cancellationWindowHours = profile.cancellationWindowHours,
            timezone = profile.timezone,
            services = services,
            schedule = schedule,
            portfolio = portfolio,
            averageRating = averageRating,
            reviewCount = reviewCount,
            isPremium = isPremium,
            slug = profile.slug,
            createdAt = profile.createdAt,
            badges = MasterBadgeService.buildBadges(averageRating, reviewCount, hasVerifiedPhone, favoritesCount),
            profileCompleteness = profileCompleteness,
            trust = trust,
            bufferMinutes = profile.bufferMinutes,
            vacationStart = profile.vacationStart,
            vacationEnd = profile.vacationEnd,
            onVacation = onVacation,
            favoritesCount = favoritesCount,
            address = profile.address,
            latitude = profile.latitude,
            longitude = profile.longitude,
        )
    }
}
