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
    fun getSlug(): String?
    fun getVacationStart(): java.time.LocalDate?
    fun getVacationEnd(): java.time.LocalDate?
    fun getFavoritesCount(): Int
    fun getTimezone(): String
    fun getBufferMinutes(): Int

    /** «Шаг записи» in minutes (master_profiles.slot_step_minutes, NOT NULL, default 15).
     *  Feeds the catalog availability probe so it computes the master's real slot grid. */
    fun getSlotStepMinutes(): Int

    /** «Тип слотов» (master_profiles.slot_type, TEXT NOT NULL, default 'FIXED') as the raw
     *  enum name. Feeds the catalog availability probe alongside [getSlotStepMinutes] —
     *  both must match the master's real configuration or the probe enumerates starts the
     *  master's own /slots never offers. */
    fun getSlotType(): String
    fun getLatitude(): Double?
    fun getLongitude(): Double?
    fun getDistanceMeters(): Double?
    fun getAvgResponseMinutes(): Double?
    fun getChatResponseAvgMinutes(): Double?
    fun getChatResponseCount(): Int?
    fun getLastActiveAt(): Instant?
    fun getCreatedAt(): Instant
    fun getProfileType(): String
    fun getWorkingSince(): Int?
    fun getBookings30dCount(): Int
    fun getInnVerified(): Boolean
    fun getPrecisionLevel(): String?
    fun getShortAddress(): String?

    /** Profile-owner user id. Drives per-row privacy masking in catalog. */
    fun getUserId(): UUID

    /** Stored landmark ("Рядом с м. Тверская, ..."). Used as public fallback
     *  when the profile is GENERALIZED and the caller is anonymous. */
    fun getLandmark(): String?

    /** Tiered-search rank (q+category mode): 1 = service-name match in the
     *  selected city, 2 = same-city category match, 3 = other-city match.
     *  Always 0 outside tiered mode. */
    fun getMatchTier(): Int
}
