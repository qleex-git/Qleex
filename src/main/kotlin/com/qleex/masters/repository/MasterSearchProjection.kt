package com.qleex.masters.repository

import java.time.Instant
import java.util.UUID

interface MasterSearchProjection {
    fun getId(): UUID
    fun getDisplayName(): String
    fun getAvatarUrl(): String?
    fun getBio(): String?
    fun getCity(): String
    fun getIsFeatured(): Boolean
    fun getSalonId(): UUID?
    fun getSalonName(): String?
    fun getAvgRating(): Double
    fun getReviewCount(): Long
    fun getBookingCount(): Long
    fun getIsPremium(): Boolean
    fun getSlug(): String?
    fun getVacationStart(): java.time.LocalDate?
    fun getVacationEnd(): java.time.LocalDate?
    fun getFavoritesCount(): Int
    fun getTimezone(): String
    fun getBufferMinutes(): Int
    fun getDistanceMeters(): Double?
    fun getAvgResponseMinutes(): Double?
    fun getLastActiveAt(): Instant?
    fun getCreatedAt(): Instant
    fun getProfileType(): String
}
