package com.qleex.masters.entity

import com.qleex.bookings.enums.SlotType
import com.qleex.masters.enums.AddressVerificationStatus
import com.qleex.masters.enums.GeoSource
import com.qleex.masters.enums.PrecisionLevel
import com.qleex.masters.enums.TaxStatus
import com.qleex.salons.entity.Salon
import com.qleex.users.entity.User
import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.EnumType
import jakarta.persistence.Enumerated
import jakarta.persistence.FetchType
import jakarta.persistence.GeneratedValue
import jakarta.persistence.GenerationType
import jakarta.persistence.Id
import jakarta.persistence.JoinColumn
import jakarta.persistence.ManyToOne
import jakarta.persistence.OneToOne
import jakarta.persistence.Table
import jakarta.persistence.Version
import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

@Entity
@Table(name = "master_profiles")
class MasterProfile(
    @OneToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "user_id", nullable = false, unique = true)
    val user: User,

    @Column(name = "display_name", nullable = false)
    var displayName: String,

    @Column(name = "avatar_url")
    var avatarUrl: String? = null,

    @Column
    var bio: String? = null,

    @Column(nullable = false)
    var city: String,

    @Column(name = "city_id")
    var cityId: String? = null,

    @Column(name = "cancellation_window_hours", nullable = false)
    var cancellationWindowHours: Int = 24,

    @Column(nullable = false)
    var timezone: String = "Europe/Moscow",

    @Column(name = "platform_fee_percent", nullable = false)
    var platformFeePercent: BigDecimal = DEFAULT_PLATFORM_FEE_PERCENT,

    @Column(name = "fee_promotion_ends_at")
    var feePromotionEndsAt: Instant? = null,

    @Column(name = "fee_promotion_t7_sent_at")
    var feePromotionT7SentAt: Instant? = null,

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "salon_id")
    var salon: Salon? = null,

    @Enumerated(EnumType.STRING)
    @Column(name = "profile_type", nullable = false)
    var profileType: com.qleex.masters.enums.MasterProfileType = com.qleex.masters.enums.MasterProfileType.INDIVIDUAL,

    @Column(name = "slug")
    var slug: String? = null,

    @Column(name = "slug_changed_at")
    var slugChangedAt: Instant? = null,

    @Column(name = "profile_completeness_percent", nullable = false)
    var profileCompletenessPercent: Int = 0,

    @Column(name = "is_featured", nullable = false)
    var isFeatured: Boolean = false,

    @Column(name = "buffer_minutes", nullable = false)
    var bufferMinutes: Int = 0,

    @Column(name = "vacation_start")
    var vacationStart: LocalDate? = null,

    @Column(name = "vacation_end")
    var vacationEnd: LocalDate? = null,

    @Column(name = "address")
    var address: String? = null,

    @Column(name = "latitude")
    var latitude: Double? = null,

    @Column(name = "longitude")
    var longitude: Double? = null,

    @Enumerated(EnumType.STRING)
    @Column(name = "geo_source")
    var geoSource: GeoSource? = null,

    @Column(name = "geo_updated_at")
    var geoUpdatedAt: Instant? = null,

    @Enumerated(EnumType.STRING)
    @Column(name = "precision_level", nullable = false)
    var precisionLevel: PrecisionLevel = PrecisionLevel.EXACT,

    @Column(name = "short_address")
    var shortAddress: String? = null,

    @Column(name = "access_notes", columnDefinition = "jsonb")
    @org.hibernate.annotations.JdbcTypeCode(org.hibernate.type.SqlTypes.JSON)
    var accessNotes: Map<String, Any?>? = null,

    @Column(name = "landmark")
    var landmark: String? = null,

    // Canonical address ids from DaData (FIAS GUID / KLADR) — de-dup + provider-independent key.
    @Column(name = "fias_id")
    var fiasId: String? = null,

    @Column(name = "kladr_id")
    var kladrId: String? = null,

    // At-home service radius in km around the profile address (null = not offered). 1..200.
    @Column(name = "service_radius_km")
    var serviceRadiusKm: Int? = null,

    @Column(name = "confidence")
    var confidence: Double? = null,

    // Trust grade of [address]/coordinates. Auto-derived on save; NEEDS_VERIFICATION
    // surfaces in the admin address-verification queue. See AddressVerificationStatus.
    @Enumerated(EnumType.STRING)
    @Column(name = "address_verification", nullable = false)
    var addressVerification: AddressVerificationStatus = AddressVerificationStatus.VERIFIED,

    @Column(name = "social_instagram")
    var socialInstagram: String? = null,

    @Column(name = "social_tiktok")
    var socialTiktok: String? = null,

    // V3 (2026-06-09) — small profile-polish fields (RU table-stakes).
    @Column(name = "social_vk")
    var socialVk: String? = null,

    @Column(name = "social_telegram")
    var socialTelegram: String? = null,

    @Column(name = "website")
    var website: String? = null,

    /** Year the master started working — drives the public "опыт N лет" badge. */
    @Column(name = "working_since")
    var workingSince: Int? = null,

    /** Curated specialization tag keys (subset of [com.qleex.masters.MasterSpecializations.ALL]). */
    @Column(name = "specialization_tags", columnDefinition = "jsonb")
    @org.hibernate.annotations.JdbcTypeCode(org.hibernate.type.SqlTypes.JSON)
    var specializationTags: List<String>? = null,

    @Column(name = "min_advance_minutes", nullable = false)
    var minAdvanceMinutes: Int = 120,

    @Column(name = "max_advance_days", nullable = false)
    var maxAdvanceDays: Int = 90,

    // feature #13 — anti-burnout daily booking cap (null = unlimited). 1..50.
    @Column(name = "max_bookings_per_day")
    var maxBookingsPerDay: Int? = null,

    /**
     * «Шаг записи» — offset between two candidate free slots, in MINUTES.
     * Allowed: 5 / 10 / 15 / 20 / 30 / 60 (enforced by `@ValidSlotStep` on the
     * upsert DTO and by the `master_profiles_slot_step_minutes_check` DB CHECK).
     * Default 15 = the grid the engine hardcoded before this setting existed.
     * Consumed by [com.qleex.bookings.SlotEngine.SlotSearchContext.slotStepMinutes].
     */
    @Column(name = "slot_step_minutes", nullable = false)
    var slotStepMinutes: Int = 15,

    /**
     * «Тип слотов» — which candidate starts the engine enumerates. FIXED (default)
     * = the even [slotStepMinutes] grid from the window start; PACKED = starts
     * anchored on the ends of the bookings already in the window. Enforced by the
     * `master_profiles_slot_type_check` CHECK (V85).
     * Consumed by [com.qleex.bookings.SlotEngine.SlotSearchContext.slotType].
     */
    @Enumerated(EnumType.STRING)
    @Column(name = "slot_type", nullable = false)
    var slotType: SlotType = SlotType.FIXED,

    /**
     * «Тип графика» (Feature 4, V90). WEEKLY (default) = the [com.qleex.masters.entity.MasterSchedule]
     * per-weekday grid, byte-identical to before. CYCLIC = the shift rotation in the `cycle*` fields
     * below, which then REPLACES the weekly grid in [com.qleex.bookings.SlotEngine]. Enforced by the
     * `master_profiles_schedule_type_check` + `master_profiles_cyclic_shape_check` CHECKs.
     */
    @Enumerated(EnumType.STRING)
    @Column(name = "schedule_type", nullable = false)
    var scheduleType: com.qleex.masters.enums.ScheduleType = com.qleex.masters.enums.ScheduleType.WEEKLY,

    /** CYCLIC: consecutive working days per cycle (≥1). Null under WEEKLY. */
    @Column(name = "cycle_work_days")
    var cycleWorkDays: Int? = null,

    /** CYCLIC: consecutive days off per cycle (≥0). Null under WEEKLY. */
    @Column(name = "cycle_off_days")
    var cycleOffDays: Int? = null,

    /** CYCLIC: the phase anchor — day 0 of the rotation is the first work day. */
    @Column(name = "cycle_anchor_date")
    var cycleAnchorDate: java.time.LocalDate? = null,

    /** CYCLIC: working hours applied to every work day. */
    @Column(name = "cycle_start_time")
    var cycleStartTime: java.time.LocalTime? = null,

    @Column(name = "cycle_end_time")
    var cycleEndTime: java.time.LocalTime? = null,

    /** Optional validity window for the schedule (null = unbounded, "infinite horizon"). */
    @Column(name = "schedule_effective_from")
    var scheduleEffectiveFrom: java.time.LocalDate? = null,

    @Column(name = "schedule_effective_to")
    var scheduleEffectiveTo: java.time.LocalDate? = null,

    @Column(name = "avg_response_minutes")
    var avgResponseMinutes: Double? = null,

    @Column(name = "confirm_count", nullable = false)
    var confirmCount: Int = 0,

    // Chat-reply responsiveness (separate from confirm-latency avgResponseMinutes so analytics
    // stay intact). Running mean of "minutes from the client's last message to the master's reply".
    @Column(name = "chat_response_avg_minutes")
    var chatResponseAvgMinutes: Double? = null,

    @Column(name = "chat_response_count", nullable = false)
    var chatResponseCount: Int = 0,

    @Column(name = "last_active_at")
    var lastActiveAt: Instant? = null,

    @Column(name = "favorites_count", nullable = false)
    var favoritesCount: Int = 0,

    // Denormalized count of COMPLETED visits in the trailing 30 days. Refreshed
    // hourly by MasterBookingCountRefresher (delta-write). Powers the public
    // "N записей за месяц" social-proof chip — completed visits only, no future.
    @Column(name = "bookings_30d_count", nullable = false)
    var bookings30dCount: Int = 0,

    /**
     * B-BE-H2 / F30 — denormalized rating cache. AVG of APPROVED reviews;
     * NULL when no approved reviews exist. Updated by [com.qleex.reviews.ReviewService]
     * in the same transaction as the underlying review change. Read by
     * [com.qleex.bookings.BookingReadEnrichmentService] to avoid a per-booking
     * extra query for the master rating badge.
     */
    @Column(name = "avg_rating")
    var avgRating: java.math.BigDecimal? = null,

    /**
     * B-BE-H2 / F30 — denormalized review count. Counts reviews of ANY
     * moderation status (matches [com.qleex.reviews.repository.ReviewRepository.countByMasterId]).
     */
    @Column(name = "review_count", nullable = false)
    var reviewCount: Int = 0,

    /**
     * V23 — profile moderation status. A profile is publicly visible only when
     * APPROVED. New profiles enter PENDING when moderation is enabled (the
     * service sets it; the entity default mirrors the V23 column default of
     * APPROVED so existing rows / flag-OFF creates stay live). See
     * [com.qleex.masters.enums.MasterModerationStatus].
     */
    @Enumerated(EnumType.STRING)
    @Column(name = "moderation_status", nullable = false)
    var moderationStatus: com.qleex.masters.enums.MasterModerationStatus =
        com.qleex.masters.enums.MasterModerationStatus.APPROVED,

    /** V23 — closed-enum rejection/block category (null unless REJECTED/BLOCKED). */
    @Enumerated(EnumType.STRING)
    @Column(name = "moderation_reason_category")
    var moderationReasonCategory: com.qleex.masters.enums.ModerationRejectionCategory? = null,

    /** V23 — free-text moderator note shown to the master (null unless REJECTED/BLOCKED). */
    @Column(name = "moderation_reason_note")
    var moderationReasonNote: String? = null,

    /** V23 — when the profile was (re)submitted into the moderation queue. */
    @Column(name = "submitted_at")
    var submittedAt: Instant? = null,

    /** V23 — when an admin last actioned (approve/reject/block) this profile. */
    @Column(name = "moderated_at")
    var moderatedAt: Instant? = null,

    /** V23 — admin user id of the last moderation action. */
    @Column(name = "moderated_by")
    var moderatedBy: UUID? = null,

    @Column(name = "is_active", nullable = false)
    var isActive: Boolean = true,

    @Column(name = "deletion_requested_at")
    var deletionRequestedAt: Instant? = null,

    @Column(name = "deletion_finalized_at")
    var deletionFinalizedAt: Instant? = null,

    @Column(name = "deletion_previously_active")
    var deletionPreviouslyActive: Boolean? = null,

    @Column(name = "deletion_last_restored_at")
    var deletionLastRestoredAt: Instant? = null,

    @Column(name = "deactivated_by_salon", nullable = false)
    var deactivatedBySalon: Boolean = false,

    /**
     * V41 — Tax status declared at master-signup wizard. NOT_SET → master
     * cannot accept bookings (gate in MasterCatalogService) and is hidden
     * from catalog. Once set, change requires admin approval.
     */
    @Enumerated(EnumType.STRING)
    @Column(name = "tax_status", nullable = false)
    var taxStatus: TaxStatus = TaxStatus.NOT_SET,

    /**
     * V41 — Self-declared ИНН (10 digits for ООО, 12 for физ.лицо/ИП).
     * Validated by checksum on write. Real verification (DaData / npd.nalog.ru)
     * happens out-of-band; until then `innVerifiedAt = null` and UI shows
     * "ИНН не подтверждён" badge.
     */
    @Column(name = "inn")
    var inn: String? = null,

    /**
     * V41 — Last successful verification of [inn] via DaData / ФНС.
     * NULL = not yet verified.
     */
    @Column(name = "inn_verified_at")
    var innVerifiedAt: Instant? = null,

    /**
     * V41 — Timestamp when master declared their tax status. Once set,
     * mutation requires admin approval (audit trail for tax disputes).
     */
    @Column(name = "tax_status_declared_at")
    var taxStatusDeclaredAt: Instant? = null,

    /**
     * V42 — Async ИНН verification retry counter. Incremented on each scheduled
     * probe; capped at 10 before manual review.
     */
    @Column(name = "inn_verify_attempts", nullable = false)
    var innVerifyAttempts: Int = 0,

    /** V42 — Last error from ИНН verification, if any. NULL on success. */
    @Column(name = "inn_verify_last_error")
    var innVerifyLastError: String? = null,

    /** V42 — When the next verification attempt should fire. NULL = no retry queued. */
    @Column(name = "inn_verify_next_attempt_at")
    var innVerifyNextAttemptAt: Instant? = null,

    /**
     * V42 — Provider that confirmed the ИНН (FNS_NPD / DADATA / MANUAL_BY_ADMIN /
     * SELF_DECLARED). NULL until verified.
     */
    @Column(name = "inn_verified_via")
    var innVerifiedVia: String? = null,

    /**
     * V42 — FNS НПД partner-binding lifecycle status. Drives the master
     * dashboard «Подключить «Мой налог»» card and the FnsNpdPartnerScheduler
     * polling cycle.
     */
    @Enumerated(EnumType.STRING)
    @Column(name = "fns_bind_status", nullable = false)
    var fnsBindStatus: com.qleex.fns.FnsBindStatus = com.qleex.fns.FnsBindStatus.NOT_BOUND,

    /** V42 — When the master successfully bound to Qleex as partner in «Мой налог». */
    @Column(name = "fns_bound_at")
    var fnsBoundAt: Instant? = null,

    /** V42 — When the master revoked the partnership (or it was force-revoked by ФНС). */
    @Column(name = "fns_revoked_at")
    var fnsRevokedAt: Instant? = null,

    /**
     * V42 — JSONB array of permission codes granted by master.
     * Example: ["INCOME_REGISTRATION","CANCEL_INCOME","INCOME_LIST"].
     * Re-fetched daily via getGrantedPermissions to detect master-side
     * revocations from «Мой налог».
     */
    @Column(name = "fns_granted_permissions", columnDefinition = "jsonb")
    @org.hibernate.annotations.JdbcTypeCode(org.hibernate.type.SqlTypes.JSON)
    var fnsGrantedPermissions: List<String>? = null,

    /** V42 — Last time the platform polled FNS for permission verification. */
    @Column(name = "fns_last_verified_at")
    var fnsLastVerifiedAt: Instant? = null,

    /** V42 — FNS-side requestId for the in-flight bind request. NULL when no request is pending. */
    @Column(name = "fns_request_id")
    var fnsRequestId: String? = null,

    /**
     * V42 — When master clicked «Подключить «Мой налог»» on dashboard.
     * Tracked separately from fnsBoundAt so we can age out stale PENDING
     * intents (default 7 days) and re-prompt the master.
     */
    @Column(name = "fns_bind_intent_at")
    var fnsBindIntentAt: Instant? = null,

    @Column(name = "created_at", nullable = false, updatable = false)
    val createdAt: Instant = Instant.now(),

    @Column(name = "updated_at", nullable = false)
    var updatedAt: Instant = Instant.now(),

    @Version
    @Column(name = "version", nullable = false)
    var version: Long = 0,

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    val id: UUID? = null,
) {
    /**
     * Effective platform fee at [now]: 0% while a promo is active, otherwise the
     * configured [platformFeePercent]. Used by PaymentCreationService at booking
     * time to snapshot the rate into the immutable Payment record. Past payments
     * keep the rate they were created at — only future bookings flip when the
     * promo expires.
     */
    fun effectivePlatformFeePercent(now: Instant): BigDecimal =
        feePromotionEndsAt
            ?.takeIf { it.isAfter(now) }
            ?.let { BigDecimal.ZERO }
            ?: platformFeePercent

    /**
     * feature #13 — the anti-burnout daily booking cap actually ENFORCED: [maxBookingsPerDay],
     * but ONLY for INDIVIDUAL profiles. For a SALON_OWNER the per-MasterProfile booking count spans
     * all staff (every salon booking carries master = the owner), which would be a salon-wide cap —
     * out of scope here (the FE exposes the setting to individual masters only). null = no cap.
     * Single source of truth shared by SlotEngine (hide) and BookingDailyCapGuard (reject).
     */
    val effectiveDailyBookingCap: Int?
        get() = maxBookingsPerDay?.takeIf { profileType == com.qleex.masters.enums.MasterProfileType.INDIVIDUAL }

    companion object {
        /**
         * Canonical post-promo fee. Mirrors the V33 migration default and the
         * landing-page promise of 5%. Founding-tier masters override this to
         * BigDecimal.ZERO via the admin UI.
         */
        val DEFAULT_PLATFORM_FEE_PERCENT: BigDecimal = BigDecimal("5.00")
    }
}
