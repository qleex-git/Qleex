package com.qleex.masters.dto

import com.fasterxml.jackson.annotation.JsonProperty
import com.qleex.bookings.enums.SlotType
import com.qleex.location.MasterLocationView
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
    val cityId: String? = null,
    @get:JsonProperty("active") val isActive: Boolean,
    val cancellationWindowHours: Int,
    val timezone: String,
    val services: List<MasterServiceDto>,
    val schedule: List<MasterScheduleDto>,
    val portfolio: List<PortfolioPhotoDto>,
    val averageRating: Double?,
    val reviewCount: Long,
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
    val shortAddress: String? = null,
    val latitude: Double? = null,
    val longitude: Double? = null,
    val precisionLevel: String = "EXACT",
    // Address trust grade for the master's own / admin views ("VERIFIED" |
    // "NEEDS_VERIFICATION"). Forced to "VERIFIED" on the public generalized view
    // so a master's unverified state never leaks to clients.
    val addressVerification: String = "VERIFIED",
    val accessNotes: Map<String, Any?>? = null,
    val landmark: String? = null,
    val fiasId: String? = null,
    val kladrId: String? = null,
    /** At-home travel radius in km (null = no at-home service). Public — shown as
     *  «выезжает в радиусе N км». Not privacy-gated: it's a coarse service fact,
     *  not an exact-address signal. */
    val serviceRadiusKm: Int? = null,
    val confidence: Double? = null,
    val socialInstagram: String? = null,
    val socialTiktok: String? = null,
    // V3 polish fields (experience years derived on the client: max(0, currentYear - workingSince)).
    val socialVk: String? = null,
    val socialTelegram: String? = null,
    val website: String? = null,
    val workingSince: Int? = null,
    val specializationTags: List<String>? = null,
    val minAdvanceMinutes: Int = 120,
    val maxAdvanceDays: Int = 90,
    /**
     * feature #13 — daily booking cap (null = unlimited). Master-facing setting only: nulled on the
     * public (generalized) view so a client/competitor can't read a master's capacity — clients just
     * see a full day as having no slots (the slot engine hides them), not "this master caps at N".
     */
    val maxBookingsPerDay: Int? = null,
    /**
     * «Шаг записи» in minutes (5/10/15/20/30/60; 15 = default). Master-facing
     * setting only — NULL on the public (generalized) view: clients consume the
     * already-computed slot list, so the cadence behind it is not their business
     * (same masking rule as [maxBookingsPerDay]).
     */
    val slotStepMinutes: Int? = null,
    /**
     * «Тип слотов» — FIXED (even grid, the default) or PACKED (starts hug existing
     * bookings). Master-facing setting only — NULL on the public (generalized) view
     * for the same reason as [slotStepMinutes]: clients consume the already-computed
     * slot list, not the rule that produced it.
     */
    val slotType: SlotType? = null,
    /**
     * «Тип графика» (Feature 4) + rotation params — master-facing config, NULL on the
     * public view like [slotStepMinutes] (clients consume the computed slots, not the rule).
     */
    val scheduleType: com.qleex.masters.enums.ScheduleType? = null,
    val cycleWorkDays: Int? = null,
    val cycleOffDays: Int? = null,
    val cycleAnchorDate: java.time.LocalDate? = null,
    val cycleStartTime: java.time.LocalTime? = null,
    val cycleEndTime: java.time.LocalTime? = null,
    val scheduleEffectiveFrom: java.time.LocalDate? = null,
    val scheduleEffectiveTo: java.time.LocalDate? = null,
    val avgResponseMinutes: Double? = null,
    val chatResponseMinutes: Double? = null,
    val lastActiveAt: Instant? = null,
    val profileType: String = "INDIVIDUAL",
    /**
     * V41 — Tax status declared by master at signup wizard. NOT_SET — wizard
     * not completed; UI shows badge «Налоговая форма не указана» and gates
     * booking. Always exposed (not masked) so client UI can render correctly.
     */
    val taxStatus: String = "NOT_SET",
    /**
     * V41 — Masked ИНН for public display (booking pre-confirm, salon
     * card). Format: first 4 + last 2 digits, middle masked with `*`.
     * Empty string when [taxStatus] = NOT_SET.
     */
    val innMasked: String = "",
    /** V41 — Whether ИНН has been verified through DaData / npd.nalog.ru. */
    val innVerified: Boolean = false,
    /** V41 — Timestamp when master declared their tax status (immutable post-set). */
    val taxStatusDeclaredAt: Instant? = null,
    /**
     * V23 — profile moderation status ("PENDING" | "APPROVED" | "REJECTED" |
     * "BLOCKED"). Drives the master's own cabinet "under review" / rejection
     * banner. NULL on the public (generalized) view — moderation state must
     * never leak to clients.
     */
    val moderationStatus: String? = null,
    /** V23 — rejection/block category (null unless REJECTED/BLOCKED). Master-view only. */
    val moderationReasonCategory: String? = null,
    /** V23 — moderator note shown to the master (null unless REJECTED/BLOCKED). Master-view only. */
    val moderationReasonNote: String? = null,
    /**
     * Account-level status ("ACTIVE" | "SUSPENDED" | "BANNED" | …) — the OWNING
     * user's status, distinct from [moderationStatus] (the profile axis). Drives an
     * "account suspended/banned" banner in the master cabinet, separate from the
     * profile "under review/rejected" banner. NULL on the public (generalized) view.
     */
    val accountStatus: String? = null,
    /**
     * Reason behind an active SUSPEND/BAN restriction (from RestrictionService),
     * shown to the master alongside [accountStatus]. NULL unless the account is
     * SUSPENDED/BANNED, and always NULL on the public (generalized) view.
     */
    val accountRestrictionReason: String? = null,
) {
    companion object {
        /**
         * Build a DTO from an entity.
         *
         * Pass `locationOverride` when serialising the DTO to a viewer who
         * is NOT the owner of a GENERALIZED profile — the override carries
         * grid-snapped coords, null address, and null accessNotes so the
         * caller never has to remember to mask manually.
         *
         * See [MasterPrivacyProjection.maskedProjection].
         */
        fun from(
            profile: MasterProfile,
            services: List<MasterServiceDto>,
            schedule: List<MasterScheduleDto>,
            portfolio: List<PortfolioPhotoDto>,
            averageRating: Double? = null,
            reviewCount: Long = 0,
            hasVerifiedPhone: Boolean = false,
            trust: MasterTrustDto? = null,
            profileCompleteness: Int = 0,
            onVacation: Boolean = false,
            favoritesCount: Int = 0,
            locationOverride: MasterLocationView? = null,
            accountRestrictionReason: String? = null,
        ) = MasterProfileDto(
            id = profile.id!!,
            userId = profile.user.id!!,
            displayName = profile.displayName,
            avatarUrl = profile.avatarUrl,
            bio = profile.bio,
            city = profile.city,
            cityId = profile.cityId,
            isActive = profile.isActive,
            cancellationWindowHours = profile.cancellationWindowHours,
            timezone = profile.timezone,
            services = services,
            schedule = schedule,
            portfolio = portfolio,
            averageRating = averageRating,
            reviewCount = reviewCount,
            slug = profile.slug,
            createdAt = profile.createdAt,
            badges = MasterBadgeService.buildBadges(averageRating, reviewCount, hasVerifiedPhone, favoritesCount, innVerified = profile.innVerifiedAt != null),
            profileCompleteness = profileCompleteness,
            trust = trust,
            bufferMinutes = profile.bufferMinutes,
            vacationStart = profile.vacationStart,
            vacationEnd = profile.vacationEnd,
            onVacation = onVacation,
            favoritesCount = favoritesCount,
            address = locationOverride?.address ?: profile.address,
            shortAddress = locationOverride?.shortAddress ?: profile.shortAddress,
            latitude = locationOverride?.latitude ?: profile.latitude,
            longitude = locationOverride?.longitude ?: profile.longitude,
            precisionLevel = profile.precisionLevel.name,
            // Never leak verification state on the public generalized view.
            addressVerification = if (locationOverride != null) "VERIFIED" else profile.addressVerification.name,
            accessNotes = if (locationOverride != null) locationOverride.accessNotes else profile.accessNotes,
            landmark = locationOverride?.landmark ?: profile.landmark,
            // Canonical ids are exact-address keys — never expose on the generalized (anon) view.
            fiasId = if (locationOverride != null) null else profile.fiasId,
            kladrId = if (locationOverride != null) null else profile.kladrId,
            serviceRadiusKm = profile.serviceRadiusKm,
            confidence = profile.confidence,
            socialInstagram = profile.socialInstagram,
            socialTiktok = profile.socialTiktok,
            socialVk = profile.socialVk,
            socialTelegram = profile.socialTelegram,
            website = profile.website,
            workingSince = profile.workingSince,
            specializationTags = profile.specializationTags,
            minAdvanceMinutes = profile.minAdvanceMinutes,
            maxAdvanceDays = profile.maxAdvanceDays,
            // Master-view-only (like moderationStatus): never leak the capacity cap to clients.
            maxBookingsPerDay = if (locationOverride != null) null else profile.maxBookingsPerDay,
            // Master-view-only, like the cap above.
            slotStepMinutes = if (locationOverride != null) null else profile.slotStepMinutes,
            // Master-view-only, like the step above.
            slotType = if (locationOverride != null) null else profile.slotType,
            // «Тип графика» (Feature 4) — master-view-only, same masking as slot config above.
            scheduleType = if (locationOverride != null) null else profile.scheduleType,
            cycleWorkDays = if (locationOverride != null) null else profile.cycleWorkDays,
            cycleOffDays = if (locationOverride != null) null else profile.cycleOffDays,
            cycleAnchorDate = if (locationOverride != null) null else profile.cycleAnchorDate,
            cycleStartTime = if (locationOverride != null) null else profile.cycleStartTime,
            cycleEndTime = if (locationOverride != null) null else profile.cycleEndTime,
            scheduleEffectiveFrom = if (locationOverride != null) null else profile.scheduleEffectiveFrom,
            scheduleEffectiveTo = if (locationOverride != null) null else profile.scheduleEffectiveTo,
            avgResponseMinutes = profile.avgResponseMinutes,
            chatResponseMinutes = MasterProfileSummaryDto.gatedChatResponse(profile.chatResponseAvgMinutes, profile.chatResponseCount),
            lastActiveAt = profile.lastActiveAt,
            profileType = profile.profileType.name,
            taxStatus = profile.taxStatus.name,
            innMasked = maskInn(profile.inn),
            innVerified = profile.innVerifiedAt != null,
            taxStatusDeclaredAt = profile.taxStatusDeclaredAt,
            // Moderation state is for the master's own view only — null it on the
            // public (locationOverride != null) path, mirroring fiasId/accessNotes.
            moderationStatus = if (locationOverride != null) null else profile.moderationStatus.name,
            moderationReasonCategory =
                if (locationOverride != null) null else profile.moderationReasonCategory?.name,
            moderationReasonNote = if (locationOverride != null) null else profile.moderationReasonNote,
            // Account-level status/reason are master-view-only (like moderation state) —
            // null on the public generalized path so an account restriction never leaks.
            accountStatus = if (locationOverride != null) null else profile.user.status.name,
            accountRestrictionReason = if (locationOverride != null) null else accountRestrictionReason,
        )

        /**
         * Mask ИНН for public display: first 4 + last 2 digits, middle replaced
         * with `*`. Returns empty string for null. Same algorithm used by
         * MasterTaxStatusService for audit metadata to keep the two views
         * consistent.
         */
        private fun maskInn(inn: String?): String {
            if (inn.isNullOrBlank()) return ""
            if (inn.length < 6) return "*".repeat(inn.length)
            return inn.take(4) + "*".repeat(inn.length - 6) + inn.takeLast(2)
        }
    }
}
