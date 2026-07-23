package com.qleex.masters

import com.qleex.auth.AccountContext
import com.qleex.bookings.enums.BookingSource
import com.qleex.bookings.enums.BookingStatus
import com.qleex.bookings.enums.SlotType
import com.qleex.bookings.repository.BookingRepository
import com.qleex.common.config.CityRecord
import com.qleex.common.config.CityRegistry
import com.qleex.common.config.CityResolution
import com.qleex.common.config.CommissionProperties
import com.qleex.common.exception.BusinessRuleException
import com.qleex.common.exception.NotFoundException
import com.qleex.common.response.ErrorCode
import com.qleex.common.validation.ALLOWED_SLOT_STEP_MINUTES
import com.qleex.masters.dto.FeeStatusDto
import com.qleex.masters.dto.MasterProfileDto
import com.qleex.masters.dto.MasterScheduleDto
import com.qleex.masters.dto.MasterServiceDto
import com.qleex.masters.dto.MasterStatsDto
import com.qleex.masters.dto.MasterTrustDto
import com.qleex.masters.dto.PortfolioPhotoDto
import com.qleex.masters.dto.ServiceVariantDto
import com.qleex.masters.dto.SlugCheckDto
import com.qleex.masters.dto.UpsertMasterProfileDto
import com.qleex.masters.entity.MasterProfile
import com.qleex.masters.entity.MasterSlugHistory
import com.qleex.masters.enums.GeoSource
import com.qleex.masters.enums.ModerationStatus
import com.qleex.masters.repository.MasterPortfolioPhotoRepository
import com.qleex.masters.repository.MasterProfileRepository
import com.qleex.masters.repository.MasterScheduleRepository
import com.qleex.masters.repository.MasterServiceRepository
import com.qleex.masters.repository.MasterSlugHistoryRepository
import com.qleex.masters.repository.ServiceVariantRepository
import com.qleex.reviews.repository.ReviewRepository
import com.qleex.users.entity.User
import com.qleex.users.enums.AuthProvider
import com.qleex.users.repository.UserAuthIdentityRepository
import com.qleex.users.repository.UserRepository
import org.springframework.cache.annotation.CacheEvict
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID

/**
 * Master profile management: create, update, slug, stats, trust, completeness scoring.
 *
 * Also provides shared helpers ([buildProfileDto], [getMasterProfileByUser], [updateCompletenessFor])
 * used by [MasterCatalogService], [MasterServiceCrudService], and [MasterPortfolioService].
 *
 * **Delegates to**: [MasterCatalogService] for public search/listing,
 * [MasterServiceCrudService] for service CRUD, [MasterPortfolioService] for portfolio.
 */
@Service
class MasterProfileService(
    private val masterProfileRepository: MasterProfileRepository,
    private val masterServiceRepository: MasterServiceRepository,
    private val masterScheduleRepository: MasterScheduleRepository,
    private val masterPortfolioPhotoRepository: MasterPortfolioPhotoRepository,
    private val serviceVariantRepository: ServiceVariantRepository,
    private val reviewRepository: ReviewRepository,
    private val slugService: SlugService,
    private val slugHistoryRepository: MasterSlugHistoryRepository,
    private val bookingRepository: BookingRepository,
    private val userAuthIdentityRepository: UserAuthIdentityRepository,
    private val userRepository: UserRepository,
    private val intakeFormRepository: com.qleex.intake.repository.IntakeFormRepository,
    private val bookingOutcomeAggregator: com.qleex.analytics.BookingOutcomeAggregator,
    private val salonRepository: com.qleex.salons.repository.SalonRepository,
    private val commissionProperties: CommissionProperties,
    private val moderationFlag: MasterModerationFeatureFlag,
    private val addressGeocodingService: com.qleex.location.AddressGeocodingService,
    private val clock: Clock,
    // Trailing-defaults (Spring injects the beans; positional test constructions ending at clock
    // stay valid — a Kotlin default is only used when no matching bean exists).
    // Shared public-visibility gate for the QR (getMasterProfileEntity) public read path.
    private val masterVisibilityPolicy: MasterVisibilityPolicy = MasterVisibilityPolicy(MasterCatalogProperties()),
    // Account-level restriction reason surfaced to the master on their own /me (Phase 3). Nullable so
    // older positional test constructions compile; Spring always injects the @Service in prod.
    private val restrictionService: com.qleex.trust.RestrictionService? = null,
) {
    companion object {
        val SLUG_CHANGE_COOLDOWN: Duration = Duration.ofDays(7)

        // V3 — social handle charset (after @-strip) + URL scheme detector for website cleaning.
        private val HANDLE_RE = Regex("^[A-Za-z0-9_.]{1,100}$")
        private val SCHEME_RE = Regex("^[a-zA-Z][a-zA-Z0-9+.-]*:")
    }

    fun resolveCity(dto: UpsertMasterProfileDto): CityRecord {
        if (dto.cityId != null) {
            return CityRegistry.findById(dto.cityId)
                ?: throw BusinessRuleException("Город с id '${dto.cityId}' не найден")
        }
        return when (val result = CityRegistry.resolve(dto.city)) {
            is CityResolution.Exact -> result.city
            is CityResolution.AliasMatch -> result.city
            is CityResolution.Ambiguous ->
                throw BusinessRuleException("Неоднозначный город '${dto.city}'. Укажите cityId")
            is CityResolution.NotFound ->
                throw BusinessRuleException("Город '${dto.city}' не поддерживается")
        }
    }

    // Master's own view: shows all photos including REJECTED
    @Transactional(readOnly = true)
    fun getMyProfile(user: User): MasterProfileDto {
        val profile = masterProfileRepository.findByUserId(user.id!!)
            ?: throw NotFoundException("Профиль мастера не найден. Сначала создайте его.")
        return buildProfileDto(profile)
    }

    fun getFeeStatus(user: User): FeeStatusDto {
        val profile = masterProfileRepository.findByUserId(user.id!!)
            ?: throw NotFoundException("Профиль мастера не найден. Сначала создайте его.")
        val now = Instant.now(clock)
        val endsAt = profile.feePromotionEndsAt
        val active = endsAt != null && endsAt.isAfter(now)
        val daysRemaining = if (active && endsAt != null) {
            // Calendar-day count, rounded up so "23h59m left" still reads as ≥1.
            val seconds = Duration.between(now, endsAt).seconds
            ((seconds + 86399L) / 86400L).coerceAtLeast(0L)
        } else {
            null
        }
        return FeeStatusDto(
            platformFeePercent = profile.platformFeePercent,
            feePromotionEndsAt = endsAt,
            effectivePercent = if (active) java.math.BigDecimal.ZERO else profile.platformFeePercent,
            daysRemaining = daysRemaining,
        )
    }

    @Transactional
    @CacheEvict(value = ["masters-list", "master-profile", "master-profile-slug", "any-master-slots"], allEntries = true)
    fun createProfile(user: User, dto: UpsertMasterProfileDto): MasterProfileDto {
        require(user.accountContext == AccountContext.MASTER) {
            "Для создания профиля мастера требуется контекст аккаунта MASTER"
        }
        if (masterProfileRepository.findByUserId(user.id!!) != null) {
            throw BusinessRuleException("Профиль мастера уже существует")
        }
        validateGeoFields(dto)
        validatePolishFields(dto)
        // cityPending (off-platform) and an explicit cityId are mutually exclusive — a
        // registry id already proves the city is supported. Reject the contradiction
        // rather than silently dropping the id.
        require(!(dto.cityPending && dto.cityId != null)) { "cityPending и cityId взаимоисключающи" }
        // Off-platform city ("моего города нет в списке"): the master picked a real,
        // DaData-verified city that isn't in CityRegistry yet. Skip resolution (which
        // would throw «не поддерживается») and create a waitlist profile (cityId = NULL).
        val resolved = if (dto.cityPending) null else resolveCity(dto)
        val cityName = resolved?.name ?: dto.city.trim()
        val cityIdValue = resolved?.id
        val cityTimezone = resolved?.timezone ?: "Europe/Moscow"
        val slug = slugService.generateSlug(dto.displayName)
        val effectiveProfileType = dto.profileType ?: com.qleex.masters.enums.MasterProfileType.INDIVIDUAL
        // Moderation gate. Flag ON → start as DRAFT (off the queue, not public); the profile
        // auto-submits to PENDING once it's go-live-ready (active services + schedule + address), so an
        // admin reviews a substantive profile, never an empty one. Flag OFF → legacy auto-publish.
        // Pending-city profiles are FORCED to DRAFT regardless of the flag: a cityId=null APPROVED
        // profile would leak into the public catalog (visibility keys off moderationStatus, not cityId).
        val now = Instant.now(clock)
        val initialModerationStatus = if (moderationFlag.isEnabled || dto.cityPending) {
            com.qleex.masters.enums.MasterModerationStatus.DRAFT
        } else {
            com.qleex.masters.enums.MasterModerationStatus.APPROVED
        }
        val derivedPrecision = dto.precisionLevel ?: run {
            if (dto.latitude == null) com.qleex.masters.enums.PrecisionLevel.NONE
            else if (effectiveProfileType == com.qleex.masters.enums.MasterProfileType.SALON_OWNER)
                com.qleex.masters.enums.PrecisionLevel.EXACT
            else com.qleex.masters.enums.PrecisionLevel.GENERALIZED
        }
        val profile = masterProfileRepository.save(
            MasterProfile(
                user = user,
                displayName = dto.displayName,
                avatarUrl = dto.avatarUrl,
                bio = dto.bio,
                city = cityName,
                cityId = cityIdValue,
                cancellationWindowHours = dto.cancellationWindowHours ?: 24,
                timezone = cityTimezone,
                slug = slug,
                address = dto.address,
                shortAddress = dto.shortAddress,
                latitude = dto.latitude,
                longitude = dto.longitude,
                geoSource = if (dto.latitude != null) (dto.geoSource ?: GeoSource.MANUAL) else null,
                geoUpdatedAt = if (dto.latitude != null) Instant.now(clock) else null,
                precisionLevel = derivedPrecision,
                accessNotes = dto.accessNotes?.takeIf { it.isNotEmpty() }
                    ?.mapValues { (_, v) -> v as Any? },
                landmark = dto.landmark,
                fiasId = dto.fiasId,
                kladrId = dto.kladrId,
                serviceRadiusKm = dto.serviceRadiusKm?.takeIf { it > 0 },
                confidence = dto.confidence,
                socialInstagram = com.qleex.common.TextNormalizer.normalizeSocialHandle(dto.socialInstagram),
                socialTiktok = com.qleex.common.TextNormalizer.normalizeSocialHandle(dto.socialTiktok),
                socialVk = cleanHandle(dto.socialVk),
                socialTelegram = cleanHandle(dto.socialTelegram),
                website = cleanWebsite(dto.website),
                workingSince = dto.workingSince,
                specializationTags = dto.tags?.distinct()?.takeIf { it.isNotEmpty() },
                minAdvanceMinutes = dto.minAdvanceMinutes ?: 120,
                maxAdvanceDays = dto.maxAdvanceDays ?: 90,
                maxBookingsPerDay = dto.maxBookingsPerDay?.takeIf { it > 0 }, // 0 = no limit → NULL
                slotStepMinutes = dto.slotStepMinutes ?: 15, // «шаг записи»; 15 = legacy engine grid
                slotType = dto.slotType ?: SlotType.FIXED, // «тип слотов»; FIXED = legacy behaviour
                profileType = effectiveProfileType,
                feePromotionEndsAt = Instant.now(clock)
                    .plus(Duration.ofDays(commissionProperties.promoDays)),
                moderationStatus = initialModerationStatus,
                submittedAt = if (initialModerationStatus == com.qleex.masters.enums.MasterModerationStatus.PENDING) now else null,
            )
        )

        // Flag the freshly-saved address for review if it's manual / low-trust.
        profile.addressVerification = deriveAddressVerification(
            profile.address, profile.geoSource, profile.latitude != null, profile.precisionLevel,
        )

        // Backfill coordinates for a typed address with no pin (best-effort).
        maybeGeocode(profile)

        // Auto-create or reactivate salon for SALON_OWNER
        if (profile.profileType == com.qleex.masters.enums.MasterProfileType.SALON_OWNER) {
            ensureSalonForOwner(user, profile.displayName)
        }

        syncAccountName(user, dto.displayName)
        updateCompleteness(profile)
        return buildProfileDto(profile)
    }

    @Transactional
    @CacheEvict(value = ["masters-list", "master-profile", "master-profile-slug", "any-master-slots"], allEntries = true)
    fun updateProfile(user: User, dto: UpsertMasterProfileDto): MasterProfileDto {
        validateGeoFields(dto)
        validatePolishFields(dto)
        require(!(dto.cityPending && dto.cityId != null)) { "cityPending и cityId взаимоисключающи" }
        // Off-platform city stays a waitlist edit (cityId = NULL); see createProfile.
        val resolved = if (dto.cityPending) null else resolveCity(dto)
        // Resolve the master's profile id, then re-load it under a pessimistic lock
        // so a concurrent admin moderation transition serialises against this edit.
        val profileId = masterProfileRepository.findByUserId(user.id!!)?.id
            ?: throw NotFoundException("Профиль мастера не найден")
        val profile = masterProfileRepository.findByIdForUpdate(profileId)
            .orElseThrow { NotFoundException("Профиль мастера не найден") }

        // V23 moderation state machine on edit:
        //   BLOCKED  → refuse the edit (permanent block).
        //   REJECTED → auto-resubmit: flip back to PENDING + restamp submittedAt,
        //              clear the previous rejection reason.
        //   APPROVED → stays APPROVED (first-approval-only; edits stay live).
        //   PENDING  → stays PENDING.
        when (profile.moderationStatus) {
            com.qleex.masters.enums.MasterModerationStatus.BLOCKED ->
                throw BusinessRuleException("Профиль заблокирован и не может быть изменён")
            com.qleex.masters.enums.MasterModerationStatus.REJECTED -> {
                // Off-platform (resolved == null → cityId stays NULL) waitlist edits must NOT
                // re-enter the moderation queue: a PENDING cityId=null profile could be approved
                // and leak into the catalog. Only a supported-city edit re-submits; otherwise the
                // profile stays REJECTED (still hidden) until the city is launched.
                if (resolved != null) {
                    profile.moderationStatus = com.qleex.masters.enums.MasterModerationStatus.PENDING
                    profile.submittedAt = Instant.now(clock)
                    profile.moderationReasonCategory = null
                    profile.moderationReasonNote = null
                }
            }
            com.qleex.masters.enums.MasterModerationStatus.DRAFT,
            com.qleex.masters.enums.MasterModerationStatus.APPROVED,
            com.qleex.masters.enums.MasterModerationStatus.PENDING,
            com.qleex.masters.enums.MasterModerationStatus.PAUSED -> {
                // DRAFT auto-submits to PENDING via updateCompleteness once required fields are present;
                // APPROVED/PENDING edits stay live / in-queue. A PAUSED master's edit stays PAUSED —
                // an admin-initiated hide is not undone by the master editing their profile. No flip here.
            }
        }

        syncAccountName(user, dto.displayName)
        profile.displayName = dto.displayName
        profile.avatarUrl = dto.avatarUrl
        profile.bio = dto.bio
        profile.city = resolved?.name ?: dto.city.trim()
        profile.cityId = resolved?.id
        // Preserve-on-omit (like minAdvanceMinutes/maxAdvanceDays/bufferMinutes) — a
        // partial PUT without this field must NOT silently reset a master's custom
        // cancellation window back to 24h (changes the late-cancellation penalty).
        if (dto.cancellationWindowHours != null) profile.cancellationWindowHours = dto.cancellationWindowHours
        profile.timezone = resolved?.timezone ?: profile.timezone
        if (dto.bufferMinutes != null) profile.bufferMinutes = dto.bufferMinutes
        profile.socialInstagram = com.qleex.common.TextNormalizer.normalizeSocialHandle(dto.socialInstagram)
        profile.socialTiktok = com.qleex.common.TextNormalizer.normalizeSocialHandle(dto.socialTiktok)
        // V3 polish fields — the profile form always sends these, so empty = clear.
        profile.socialVk = cleanHandle(dto.socialVk)
        profile.socialTelegram = cleanHandle(dto.socialTelegram)
        profile.website = cleanWebsite(dto.website)
        profile.workingSince = dto.workingSince
        profile.specializationTags = dto.tags?.distinct()?.takeIf { it.isNotEmpty() }
        if (dto.minAdvanceMinutes != null) profile.minAdvanceMinutes = dto.minAdvanceMinutes
        if (dto.maxAdvanceDays != null) profile.maxAdvanceDays = dto.maxAdvanceDays
        // feature #13 — preserve-on-omit; 0 = "no limit" → NULL (sentinel, like serviceRadiusKm).
        if (dto.maxBookingsPerDay != null) profile.maxBookingsPerDay = dto.maxBookingsPerDay.takeIf { it > 0 }
        // «Шаг записи» — preserve-on-omit; the allowed set is enforced by @ValidSlotStep on the DTO
        // and, as a backstop, by the master_profiles_slot_step_minutes_check CHECK (V83).
        if (dto.slotStepMinutes != null) profile.slotStepMinutes = dto.slotStepMinutes
        // «Тип слотов» — preserve-on-omit, same contract as the step above.
        if (dto.slotType != null) profile.slotType = dto.slotType
        val addressBeforeGeo = profile.address
        applyGeoFields(profile, dto)
        // Geocode only when the address actually CHANGED this save (and no coords
        // were supplied). Never on unrelated edits (bio/logo) — the edit form
        // re-submits the same address on every save, so a plain `latitude == null`
        // check would re-spend DaData and clobber an admin's manual address
        // approval on each unrelated save.
        if (profile.address != addressBeforeGeo) maybeGeocode(profile)

        // Handle profile type switch
        val newType = dto.profileType
        if (newType != null && newType != profile.profileType) {
            profile.profileType = newType
            when (newType) {
                com.qleex.masters.enums.MasterProfileType.SALON_OWNER ->
                    ensureSalonForOwner(user, profile.displayName)
                com.qleex.masters.enums.MasterProfileType.INDIVIDUAL -> {
                    val salon = salonRepository.findByOwnerId(user.id!!)
                    if (salon != null && salon.isActive) {
                        salon.isActive = false
                        salon.updatedAt = Instant.now(clock)
                    }
                }
            }
        }

        profile.updatedAt = Instant.now(clock)
        masterProfileRepository.save(profile)
        updateCompleteness(profile)
        return buildProfileDto(profile)
    }

    /**
     * Targeted update of the inter-appointment buffer ONLY. Unlike updateProfile
     * (full-replace), this never touches address/geo/socials/specialization — the
     * schedule page's buffer control must not clobber the rest of the profile.
     */
    @Transactional
    @CacheEvict(value = ["masters-list", "master-profile", "master-profile-slug", "any-master-slots"], allEntries = true)
    fun updateBufferMinutes(user: User, bufferMinutes: Int): MasterProfileDto {
        if (bufferMinutes < 0 || bufferMinutes > 120) {
            throw BusinessRuleException("Перерыв должен быть от 0 до 120 минут")
        }
        val profile = masterProfileRepository.findByUserId(user.id!!)
            ?: throw NotFoundException("Профиль мастера не найден")
        profile.bufferMinutes = bufferMinutes
        profile.updatedAt = Instant.now(clock)
        masterProfileRepository.save(profile)
        return buildProfileDto(profile)
    }

    /**
     * Feature #13 — targeted update of the anti-burnout daily booking cap ONLY.
     * `0` = "no limit" (stored as NULL); `1..50` = the cap. Like [updateBufferMinutes],
     * never touches the rest of the profile (the schedule page's cap control must not
     * clobber address/geo/socials). Invalidates the slot/catalog caches so the new cap
     * takes effect immediately on the public availability surfaces.
     */
    @Transactional
    @CacheEvict(value = ["masters-list", "master-profile", "master-profile-slug", "any-master-slots"], allEntries = true)
    fun updateMaxBookingsPerDay(user: User, maxBookingsPerDay: Int): MasterProfileDto {
        if (maxBookingsPerDay < 0 || maxBookingsPerDay > 50) {
            throw BusinessRuleException("Лимит записей в день должен быть от 0 до 50")
        }
        val profile = masterProfileRepository.findByUserId(user.id!!)
            ?: throw NotFoundException("Профиль мастера не найден")
        profile.maxBookingsPerDay = maxBookingsPerDay.takeIf { it > 0 } // 0 = no limit → NULL
        profile.updatedAt = Instant.now(clock)
        masterProfileRepository.save(profile)
        return buildProfileDto(profile)
    }

    /**
     * Targeted update of «шаг записи» (slot cadence) ONLY. Like [updateBufferMinutes],
     * never touches address/geo/socials/specialization — the schedule page's step control
     * must not clobber the rest of the profile, which is exactly what the old
     * partial-DTO-through-the-full-replace-PUT approach did. Invalidates the slot/catalog
     * caches so the new cadence shows up immediately on the public availability surfaces.
     */
    @Transactional
    @CacheEvict(value = ["masters-list", "master-profile", "master-profile-slug", "any-master-slots"], allEntries = true)
    fun updateSlotStepMinutes(user: User, slotStepMinutes: Int, slotType: SlotType? = null): MasterProfileDto {
        // Backstop for callers that bypass @ValidSlotStep on the DTO; the DB CHECK
        // master_profiles_slot_step_minutes_check (V83) is the last line of defence.
        if (slotStepMinutes !in ALLOWED_SLOT_STEP_MINUTES) {
            throw BusinessRuleException("Шаг записи должен быть одним из: 5, 10, 15, 20, 30, 60 минут")
        }
        val profile = masterProfileRepository.findByUserId(user.id!!)
            ?: throw NotFoundException("Профиль мастера не найден")
        profile.slotStepMinutes = slotStepMinutes
        // «Тип слотов» rides on the same endpoint: step and type are one control group
        // («сетка записи»). null = field omitted → preserve, which keeps the pre-type
        // request body `{"slotStepMinutes":N}` valid and inert on the type.
        if (slotType != null) profile.slotType = slotType
        profile.updatedAt = Instant.now(clock)
        masterProfileRepository.save(profile)
        return buildProfileDto(profile)
    }

    /**
     * «Тип графика» (Feature 4) — switch a master between the weekly grid and a cyclic
     * rotation. Targeted endpoint (not the full-replace PUT), same rationale as slot-step.
     * Cross-field validation here mirrors the DB `master_profiles_cyclic_shape_check`; on
     * WEEKLY the rotation columns are cleared so no stale config lingers or trips the CHECK.
     */
    @Transactional
    fun updateScheduleConfig(user: User, dto: com.qleex.masters.dto.SetScheduleConfigDto): MasterProfileDto {
        val type = dto.scheduleType ?: throw BusinessRuleException("Тип графика обязателен")
        val profile = masterProfileRepository.findByUserId(user.id!!)
            ?: throw NotFoundException("Профиль мастера не найден")

        if (type == com.qleex.masters.enums.ScheduleType.CYCLIC) {
            val workDays = dto.cycleWorkDays ?: throw BusinessRuleException("Укажите число рабочих дней")
            val offDays = dto.cycleOffDays ?: throw BusinessRuleException("Укажите число выходных дней")
            val anchor = dto.cycleAnchorDate ?: throw BusinessRuleException("Укажите дату начала цикла")
            val start = dto.cycleStartTime ?: throw BusinessRuleException("Укажите время начала работы")
            val end = dto.cycleEndTime ?: throw BusinessRuleException("Укажите время окончания работы")
            if (workDays < 1) throw BusinessRuleException("Рабочих дней в цикле должно быть не меньше одного")
            if (offDays < 0) throw BusinessRuleException("Число выходных не может быть отрицательным")
            if (workDays + offDays < 1) throw BusinessRuleException("Длина цикла должна быть не меньше одного дня")
            if (!start.isBefore(end)) throw BusinessRuleException("Время начала должно быть раньше времени окончания")
            val from = dto.scheduleEffectiveFrom
            val to = dto.scheduleEffectiveTo
            if (from != null && to != null && to.isBefore(from)) {
                throw BusinessRuleException("Дата окончания периода раньше даты начала")
            }
            profile.scheduleType = com.qleex.masters.enums.ScheduleType.CYCLIC
            profile.cycleWorkDays = workDays
            profile.cycleOffDays = offDays
            profile.cycleAnchorDate = anchor
            profile.cycleStartTime = start
            profile.cycleEndTime = end
            profile.scheduleEffectiveFrom = from
            profile.scheduleEffectiveTo = to
        } else {
            // Back to WEEKLY: clear the rotation so it neither lingers in reads nor trips the CHECK.
            profile.scheduleType = com.qleex.masters.enums.ScheduleType.WEEKLY
            profile.cycleWorkDays = null
            profile.cycleOffDays = null
            profile.cycleAnchorDate = null
            profile.cycleStartTime = null
            profile.cycleEndTime = null
            profile.scheduleEffectiveFrom = null
            profile.scheduleEffectiveTo = null
        }
        profile.updatedAt = Instant.now(clock)
        masterProfileRepository.save(profile)
        return buildProfileDto(profile)
    }

    /**
     * Idempotent: create salon if missing, reactivate if deactivated.
     */
    private fun ensureSalonForOwner(user: User, displayName: String) {
        val existing = salonRepository.findByOwnerId(user.id!!)
        if (existing == null) {
            salonRepository.save(
                com.qleex.salons.entity.Salon(name = displayName, owner = user)
            )
        } else if (!existing.isActive) {
            existing.isActive = true
            existing.updatedAt = Instant.now(clock)
        }
    }

    @Transactional
    @CacheEvict(value = ["masters-list", "master-profile", "master-profile-slug"], allEntries = true)
    fun updateSlug(user: User, slugRaw: String): MasterProfileDto {
        val profile = getMasterProfileByUser(user)

        if (profile.slugChangedAt != null) {
            val nextAllowed = profile.slugChangedAt!!.plus(SLUG_CHANGE_COOLDOWN)
            if (Instant.now(clock).isBefore(nextAllowed)) {
                throw BusinessRuleException("Slug можно менять не чаще одного раза в 7 дней", ErrorCode.SLUG_COOLDOWN)
            }
        }

        val result = slugService.validate(slugRaw, excludeMasterId = profile.id)
        if (result.error != null) throw BusinessRuleException(result.error, ErrorCode.SLUG_TAKEN)
        val newSlug = result.normalized

        if (profile.slug == newSlug) return buildProfileDto(profile)

        val oldSlug = profile.slug
        if (oldSlug != null && !slugHistoryRepository.existsBySlug(oldSlug)) {
            slugHistoryRepository.save(
                MasterSlugHistory(master = profile, slug = oldSlug, replacedBy = newSlug)
            )
        }

        profile.slug = newSlug
        profile.slugChangedAt = Instant.now(clock)
        profile.updatedAt = Instant.now(clock)
        masterProfileRepository.save(profile)
        return buildProfileDto(profile)
    }

    fun checkSlugAvailability(slugRaw: String, masterId: UUID): SlugCheckDto {
        val normalized = slugService.normalize(slugRaw)
        val taken = slugService.isTaken(normalized, excludeMasterId = masterId)
        val suggestion = if (taken) slugService.ensureUnique(normalized) else null
        return SlugCheckDto(available = !taken, suggestion = suggestion, normalized = normalized)
    }

    // ── Completeness scoring ──────────────────────────────────────────────────

    /**
     * Strength %, weighted so the REQUIRED set (what a master must have to take bookings and be worth
     * reviewing) is ~90% and the OPTIONAL "strengthen" set is the last 10%. This makes the progress bar
     * honest: a master is at 90% exactly when they're go-live-ready, and the final 10% nudges the
     * profile-quality work (bio / avatar / portfolio) the catalog rewards.
     *
     *   Required (90): name 10 + city 10 + location 20 + services 25 + schedule 25
     *   Optional (10): bio 4 + avatar 3 + portfolio 3
     *
     * "location" is a fixed address OR a service radius (at-home / выезд masters have no street address).
     */
    fun calculateCompleteness(profile: MasterProfile): Int {
        var score = 0
        // Required — foundation + bookable.
        if (profile.displayName.isNotBlank()) score += 10
        if (profile.city.isNotBlank()) score += 10
        if (hasLocation(profile)) score += 20
        if (masterServiceRepository.existsByMasterIdAndIsActiveTrue(profile.id!!)) score += 25
        if (masterScheduleRepository.existsByMasterId(profile.id!!)) score += 25
        // Optional — strengthen.
        if (!profile.bio.isNullOrBlank()) score += 4
        if (!profile.avatarUrl.isNullOrBlank()) score += 3
        if (masterPortfolioPhotoRepository.existsByMasterId(profile.id!!)) score += 3
        return score
    }

    private fun updateCompleteness(profile: MasterProfile) {
        profile.profileCompletenessPercent = calculateCompleteness(profile)
        maybeSubmitForReview(profile)
        masterProfileRepository.save(profile)
    }

    /** A fixed street address OR a service radius (at-home / выезд masters) satisfies the location need. */
    private fun hasLocation(profile: MasterProfile): Boolean =
        !profile.address.isNullOrBlank() || (profile.serviceRadiusKm ?: 0) > 0

    /**
     * Auto-submit a DRAFT profile to the moderation queue once it's go-live-ready (active services +
     * schedule + location). This is what makes "we review your profile only after it's filled" true: a
     * freshly-created profile sits in DRAFT (off the queue, not public) until the required set is
     * complete, then enters PENDING so an admin reviews a substantive profile — never an empty one.
     * No-op unless moderation is enabled and the profile is still a DRAFT.
     */
    private fun maybeSubmitForReview(profile: MasterProfile) {
        if (!moderationFlag.isEnabled) return
        // Off-platform city (cityId = NULL): never auto-submit. A pending-city master has no
        // address so hasLocation() is already false today, but this guard makes the "stays hidden
        // until the city launches" invariant explicit and leak-proof even if that changes.
        if (profile.cityId == null) return
        if (profile.moderationStatus != com.qleex.masters.enums.MasterModerationStatus.DRAFT) return
        val id = profile.id ?: return
        val ready = hasLocation(profile) &&
            masterServiceRepository.existsByMasterIdAndIsActiveTrue(id) &&
            masterScheduleRepository.existsByMasterId(id)
        if (ready) {
            profile.moderationStatus = com.qleex.masters.enums.MasterModerationStatus.PENDING
            profile.submittedAt = Instant.now(clock)
        }
    }

    /** Entry point for sibling services (MasterScheduleCommandService, MasterServiceCrudService, MasterPortfolioService). */
    fun updateCompletenessFor(profile: MasterProfile) = updateCompleteness(profile)

    // ── Stats & Trust ─────────────────────────────────────────────────────────

    @Transactional(readOnly = true)
    fun getMasterStats(user: User): MasterStatsDto {
        val profile = getMasterProfileByUser(user)
        val masterId = profile.id!!
        val outcome = bookingOutcomeAggregator.aggregate(
            com.qleex.analytics.AnalyticsPeriod.allTime(), masterIdFilter = masterId,
        )
        val avgRating = reviewRepository.averageRatingByMasterId(masterId)
        // APPROVED-only — matches refreshRatingCache (the persisted review_count) and
        // the publicly-visible review list; countByMasterId would split-brain the count.
        val reviewCount = reviewRepository.countApprovedByMasterId(masterId)
        val now = Instant.now(clock)
        val memberDays = Duration.between(profile.createdAt, now).toDays()

        // Growth signals (Продвижение hub): shared-link attribution + 7-day deltas + behavioral badges.
        val since7d = now.minus(Duration.ofDays(7))
        val sharedBookings = bookingRepository.countByMasterIdAndSource(masterId, BookingSource.SHARED)
        val bookingsLast7d = bookingRepository.countByMasterIdCreatedSince(masterId, since7d)
        val reviewsLast7d = reviewRepository.countApprovedByMasterIdSince(masterId, since7d)

        val activeServices = masterServiceRepository.findAllByMasterIdAndIsActiveTrue(masterId)
        val allAutoConfirm = activeServices.isNotEmpty() && activeServices.all { it.autoConfirm }
        // top_of_week: own rank (busier-count + 1) within the top MAX_RANK by new bookings this week.
        val isTopOfWeek = bookingsLast7d > 0 &&
            bookingRepository.countMastersBusierSince(since7d, bookingsLast7d) < MasterBadgeService.TOP_OF_WEEK_MAX_RANK
        val behavioralBadges = MasterBadgeService.buildBehavioralBadges(
            allActiveServicesAutoConfirm = allAutoConfirm,
            bookings30dCount = profile.bookings30dCount,
            isTopOfWeek = isTopOfWeek,
        )

        return MasterStatsDto(
            totalBookings = outcome.total,
            completedBookings = outcome.completed,
            cancelledByClient = outcome.cancelledByClient,
            cancelledByMaster = outcome.cancelledByMaster,
            noShowCount = outcome.noShow,
            averageRating = avgRating,
            reviewCount = reviewCount,
            completionRate = outcome.completionRate?.toInt(),
            memberSinceDays = memberDays,
            profileCompleteness = profile.profileCompletenessPercent,
            favoritesCount = profile.favoritesCount,
            sharedBookings = sharedBookings,
            bookingsLast7d = bookingsLast7d,
            reviewsLast7d = reviewsLast7d,
            behavioralBadges = behavioralBadges,
        )
    }

    @Transactional(readOnly = true)
    fun getMasterTrust(profile: MasterProfile): MasterTrustDto {
        val masterId = profile.id!!
        val completed = bookingRepository.countByMasterIdAndStatus(masterId, BookingStatus.COMPLETED)
        val hasVerifiedPhone = userAuthIdentityRepository.existsByUserIdAndProviderAndAccountContext(
            profile.user.id!!, AuthProvider.PHONE, AccountContext.MASTER
        )

        return MasterTrustDto(
            completedBookings = completed,
            memberSince = profile.createdAt,
            hasVerifiedPhone = hasVerifiedPhone,
        )
    }

    // ── onVacation helper ───────────────────────────────────────────────────

    fun isOnVacation(master: MasterProfile): Boolean {
        val today = LocalDate.now(clock.withZone(ZoneId.of(master.timezone)))
        return master.vacationStart != null && master.vacationEnd != null &&
            !today.isBefore(master.vacationStart) && !today.isAfter(master.vacationEnd)
    }

    // ── Geo validation ──────────────────────────────────────────────────────

    // ── V3 polish-field validation + XSS-safe cleaning ──

    /**
     * Single source of truth for the master's name: the profile display name IS the account name.
     * Saving the profile mirrors displayName onto user.name so the sidebar / TopBar / admin / audit
     * all show the same value the master typed. Blank is ignored (never wipes the account name —
     * displayName is required min-1 anyway). The user entity from @AuthenticationPrincipal is
     * detached, so it must be saved explicitly (mirrors WhoamiController.updateMe).
     */
    private fun syncAccountName(user: User, displayName: String) {
        val name = displayName.trim().takeIf { it.isNotEmpty() } ?: return
        if (user.name != name) {
            user.name = name
            userRepository.save(user)
        }
    }

    /** Specialization keys must be in the curated allowlist; workingSince ≤ current year. */
    private fun validatePolishFields(dto: UpsertMasterProfileDto) {
        dto.tags?.let { tags ->
            require(tags.size <= MasterSpecializations.MAX_TAGS) { "too many specialization tags" }
            require(tags.all { it in MasterSpecializations.ALL }) { "unknown specialization tag" }
        }
        dto.workingSince?.let {
            val currentYear = java.time.Year.now(clock).value
            require(it in 1950..currentYear) { "workingSince must be in 1950..$currentYear" }
        }
    }

    /** A social handle: trim + strip leading @, then enforce a safe charset (the card
     *  builds links as https://vk.com/{handle} etc., so the handle must not break out). */
    private fun cleanHandle(raw: String?): String? {
        val h = com.qleex.common.TextNormalizer.normalizeSocialHandle(raw) ?: return null
        require(HANDLE_RE.matches(h)) { "invalid social handle" }
        return h
    }

    /** Website: http(s) only (reject javascript:/data:/…); scheme-less input gets https://. */
    private fun cleanWebsite(raw: String?): String? {
        val w = raw?.trim()?.ifBlank { null } ?: return null
        val full = when {
            w.startsWith("http://") || w.startsWith("https://") -> w
            SCHEME_RE.containsMatchIn(w) -> throw IllegalArgumentException("website must be http(s)")
            else -> "https://$w"
        }
        require(full.length <= 500) { "website too long" }
        return full
    }

    private fun validateGeoFields(dto: UpsertMasterProfileDto) {
        val hasLat = dto.latitude != null
        val hasLng = dto.longitude != null
        require(hasLat == hasLng) { "latitude и longitude должны быть оба заданы или оба null" }
        if (dto.latitude != null) {
            require(dto.latitude in -90.0..90.0) { "latitude должна быть от -90 до 90" }
            require(dto.longitude!! in -180.0..180.0) { "longitude должна быть от -180 до 180" }
            require(!dto.address.isNullOrBlank()) {
                "address обязателен, если указаны координаты"
            }
        }
        // accessNotes: each value must be non-empty and ≤ 200 chars (Jakarta can't
        // express this over a Map; service-level check keeps DTO simple).
        dto.accessNotes?.forEach { (k, v) ->
            require(v.length <= 200) { "accessNotes.$k слишком длинное (макс. 200 символов)" }
        }
    }

    private fun applyGeoFields(profile: MasterProfile, dto: UpsertMasterProfileDto) {
        // Snapshot the pre-apply geo state so we can tell whether the master
        // actually changed their location vs. merely saved an unrelated field.
        val prevAddress = profile.address
        val prevShortAddress = profile.shortAddress
        val prevLatitude = profile.latitude
        val prevLongitude = profile.longitude
        val prevVerification = profile.addressVerification

        profile.address = dto.address
        profile.shortAddress = dto.shortAddress

        val hasLat = dto.latitude != null
        if (hasLat) {
            profile.latitude = dto.latitude
            profile.longitude = dto.longitude
            // Preserve the existing source on partial updates that don't re-send it
            // (MasterProfileDto doesn't expose geoSource, so the edit form / onboarding
            // patch omit it). Without `?: profile.geoSource` a bio-only save would
            // default to MANUAL and wrongly flip a geocoded address to NEEDS_VERIFICATION.
            profile.geoSource = dto.geoSource ?: profile.geoSource ?: GeoSource.MANUAL
            profile.geoUpdatedAt = Instant.now(clock)
            // Precision: trust DTO if provided; otherwise PRESERVE the master's
            // existing precision (the edit form never re-sends precisionLevel, so
            // re-deriving here would silently downgrade an opted-in EXACT master to
            // GENERALIZED on any save). Only derive a fresh default when there is
            // no real precision yet (NONE = coords being added for the first time).
            profile.precisionLevel = dto.precisionLevel
                ?: profile.precisionLevel.takeIf { it != com.qleex.masters.enums.PrecisionLevel.NONE }
                ?: run {
                    if (profile.profileType == com.qleex.masters.enums.MasterProfileType.SALON_OWNER ||
                        profile.salon != null) {
                        com.qleex.masters.enums.PrecisionLevel.EXACT
                    } else {
                        com.qleex.masters.enums.PrecisionLevel.GENERALIZED
                    }
                }
        } else if (dto.address == null) {
            // Explicit clear: both address and coordinates null → clear all geo
            profile.latitude = null
            profile.longitude = null
            profile.geoSource = null
            profile.geoUpdatedAt = null
            profile.precisionLevel = com.qleex.masters.enums.PrecisionLevel.NONE
            profile.fiasId = null
            profile.kladrId = null
        }
        // If address != null but lat/lng null → address updated, coordinates preserved

        // Access notes: only update when DTO provided the field (so partial updates
        // without this field do not clear existing arrival details).
        if (dto.accessNotes != null) {
            profile.accessNotes = dto.accessNotes.takeIf { it.isNotEmpty() }
                ?.mapValues { (_, v) -> v as Any? }
        }

        // Landmark and confidence: cheap string/double fields — only apply
        // when DTO provided them (partial updates preserve current values).
        dto.landmark?.let { profile.landmark = it }
        // Canonical ids travel with a resolved address; preserve on partial saves that
        // omit them (the edit form re-sends coords even on a bio-only save). Cleared
        // above on the explicit address+coords clear.
        dto.fiasId?.let { profile.fiasId = it }
        dto.kladrId?.let { profile.kladrId = it }
        // At-home radius: preserve on partial saves that omit it (?.let); an explicit
        // 0 from the full profile form means "turn off at-home" → stored as NULL.
        dto.serviceRadiusKm?.let { profile.serviceRadiusKm = it.takeIf { v -> v > 0 } }
        dto.confidence?.let { profile.confidence = it }

        // Re-derive the verification grade ONLY when the location actually changed.
        // Otherwise preserve the current grade — critically, an admin APPROVE
        // (addressVerification=VERIFIED on a still-MANUAL address) must survive the
        // master's next unrelated save; re-deriving would re-flag it NEEDS_VERIFICATION
        // and bounce the master back into the moderation queue forever.
        val geoChanged = profile.address != prevAddress ||
            profile.shortAddress != prevShortAddress ||
            profile.latitude != prevLatitude ||
            profile.longitude != prevLongitude
        profile.addressVerification = if (geoChanged) {
            deriveAddressVerification(
                profile.address, profile.geoSource, profile.latitude != null, profile.precisionLevel,
            )
        } else {
            prevVerification
        }
    }

    /**
     * Best-effort server-side geocode: when a profile has an address but no
     * coordinates (typed manually, not via the map picker), resolve coords via
     * DaData so «Маршрут» and the map thumbnail work. No-op when coords already
     * exist (never re-spends), when geocoding is disabled, or when DaData can't
     * resolve. Stamps GEOCODER provenance; precision/qc_geo flows into
     * [deriveAddressVerification], so a low-precision (AREA) result lands in the
     * admin review queue rather than being auto-trusted as an exact pin.
     *
     * The DaData call is synchronous inside this `@Transactional` save, so it can
     * hold the JDBC connection for up to `timeoutMs`. Acceptable for an
     * interactive single-profile save (low concurrency); a BULK backfill MUST run
     * each row in its own short transaction and never under one umbrella tx.
     */
    private fun maybeGeocode(profile: MasterProfile) {
        if (profile.latitude != null) return
        val addr = profile.address?.takeIf { it.isNotBlank() } ?: return
        val r = addressGeocodingService.geocode(addr) ?: return
        applyGeocodeResult(profile, r)
    }

    /** Stamp a geocode result onto a profile (shared by live save + backfill). */
    private fun applyGeocodeResult(profile: MasterProfile, r: com.qleex.location.GeocodeResult) {
        profile.latitude = r.latitude
        profile.longitude = r.longitude
        profile.geoSource = GeoSource.GEOCODER
        profile.geoUpdatedAt = Instant.now(clock)
        profile.precisionLevel = r.precisionLevel
        r.fiasId?.let { profile.fiasId = it }
        r.kladrId?.let { profile.kladrId = it }
        r.confidence?.let { profile.confidence = it }
        profile.addressVerification = deriveAddressVerification(
            profile.address, profile.geoSource, true, profile.precisionLevel,
        )
    }

    /**
     * Persist a pre-computed geocode result for one master in its OWN short
     * transaction (the DaData HTTP call already happened OUTSIDE this tx — see
     * GeocodeBackfillService). Idempotent: a no-op if coords were set meanwhile.
     * @return true if coordinates were written.
     */
    @Transactional
    fun applyBackfilledGeocode(profileId: java.util.UUID, r: com.qleex.location.GeocodeResult): Boolean {
        val profile = masterProfileRepository.findById(profileId).orElse(null) ?: return false
        if (profile.latitude != null) return false
        applyGeocodeResult(profile, r)
        masterProfileRepository.save(profile)
        return true
    }

    /**
     * Evict the catalog/profile caches ONCE after a bulk geocode backfill. Kept
     * separate from [applyBackfilledGeocode] so the per-row writes don't each fire
     * an `allEntries=true` eviction (which would blow the whole catalog cache on
     * every row and cause a miss storm mid-backfill).
     */
    @CacheEvict(value = ["masters-list", "master-profile", "master-profile-slug", "any-master-slots"], allEntries = true)
    fun evictCatalogCaches() {}

    /**
     * Trust grade for a saved address. A hand-typed (MANUAL) address, a
     * coordinate-less address, or a low-precision one (AREA/NONE) needs an admin
     * to eyeball it; a geocoded EXACT/GENERALIZED address with coordinates is
     * trusted. An empty address has nothing to review → VERIFIED. Keep in sync
     * with the V8 backfill.
     */
    private fun deriveAddressVerification(
        address: String?,
        geoSource: GeoSource?,
        hasCoords: Boolean,
        precision: com.qleex.masters.enums.PrecisionLevel,
    ): com.qleex.masters.enums.AddressVerificationStatus {
        if (address.isNullOrBlank() && !hasCoords) {
            return com.qleex.masters.enums.AddressVerificationStatus.VERIFIED
        }
        // Whitelist trusted provenance instead of blacklisting only MANUAL:
        // a real geocode (GEOCODER — the FE maps DaData → GEOCODER) or an
        // explicit device-geolocation pick (BROWSER) is trusted; MANUAL
        // (hand-typed) and IMPORT (bulk, unknown provenance) need an admin to
        // eyeball them. Previously IMPORT slipped through as auto-VERIFIED.
        val trustedSource = geoSource == GeoSource.GEOCODER || geoSource == GeoSource.BROWSER
        val lowTrust = !hasCoords ||
            !trustedSource ||
            precision == com.qleex.masters.enums.PrecisionLevel.AREA ||
            precision == com.qleex.masters.enums.PrecisionLevel.NONE
        return if (lowTrust) {
            com.qleex.masters.enums.AddressVerificationStatus.NEEDS_VERIFICATION
        } else {
            com.qleex.masters.enums.AddressVerificationStatus.VERIFIED
        }
    }

    // ── Shared lookups ──────────────────────────────────────────────────────

    fun getMasterProfileByUser(user: User): MasterProfile =
        masterProfileRepository.findByUserId(user.id!!)
            ?: throw NotFoundException("Профиль мастера не найден")

    fun getMasterProfileEntity(masterId: UUID): MasterProfile {
        val profile = masterProfileRepository.findById(masterId)
            .orElseThrow { NotFoundException("Мастер не найден") }
        // Public read path (e.g. QR-code endpoint) — gate on the shared visibility
        // policy so a self-deactivated / banned / suspended / non-APPROVED / PAUSED
        // master 404s exactly like the catalog. The master's own cabinet uses getMyProfile.
        if (!masterVisibilityPolicy.isPubliclyVisible(profile)) throw NotFoundException("Мастер не найден")
        return profile
    }

    @Transactional(readOnly = true)
    fun buildProfileDto(
        profile: MasterProfile,
        filterRejected: Boolean = false,
        locationOverride: com.qleex.location.MasterLocationView? = null,
    ): MasterProfileDto {
        val serviceEntities = masterServiceRepository.findAllByMasterIdAndIsActiveTrue(profile.id!!)
            .sortedWith(compareBy({ it.sortOrder }, { it.name }))
        val serviceIds = serviceEntities.map { it.id!! }
        val variantEntitiesByServiceId = if (serviceIds.isNotEmpty()) {
            serviceVariantRepository.findAllByServiceIdInAndIsActiveTrue(serviceIds)
                .groupBy { it.service.id!! }
        } else {
            emptyMap()
        }
        val intakeFormServiceIds = if (serviceIds.isNotEmpty()) {
            intakeFormRepository.findAllByServiceIdInAndIsActiveTrue(serviceIds)
                .map { it.service.id!! }.toSet()
        } else {
            emptySet()
        }
        val services = serviceEntities.map { s ->
            val variants = variantEntitiesByServiceId[s.id]
                ?.sortedBy { it.sortOrder }
                ?.map { ServiceVariantDto.from(it) } ?: emptyList()
            MasterServiceDto.from(s, variants, hasIntakeForm = s.id in intakeFormServiceIds)
        }
        val schedule = masterScheduleRepository.findAllByMasterId(profile.id!!)
            .map { MasterScheduleDto.from(it) }
        val allPhotos = masterPortfolioPhotoRepository.findAllByMasterIdOrderBySortOrderAsc(profile.id!!)
        val portfolio = (if (filterRejected) allPhotos.filter { it.moderationStatus != ModerationStatus.REJECTED } else allPhotos)
            .map { PortfolioPhotoDto.from(it) }
        val avgRating = reviewRepository.averageRatingByMasterId(profile.id!!)
        // APPROVED-only — consistent with refreshRatingCache + the visible review list.
        val reviewCount = reviewRepository.countApprovedByMasterId(profile.id!!)
        val hasVerifiedPhone = userAuthIdentityRepository.existsByUserIdAndProviderAndAccountContext(
            profile.user.id!!, AuthProvider.PHONE, AccountContext.MASTER
        )
        val trust = getMasterTrust(profile)
        // Owner-only (locationOverride == null): surface the account-level restriction
        // reason for the master's cabinet banner. Skipped entirely on the public path.
        val accountRestrictionReason =
            if (locationOverride == null) {
                restrictionService?.activeRestrictionReason(profile.user.id!!, profile.user.status)
            } else {
                null
            }
        return MasterProfileDto.from(
            profile, services, schedule, portfolio, avgRating, reviewCount,
            hasVerifiedPhone = hasVerifiedPhone,
            trust = trust,
            profileCompleteness = profile.profileCompletenessPercent,
            onVacation = isOnVacation(profile),
            favoritesCount = profile.favoritesCount,
            locationOverride = locationOverride,
            accountRestrictionReason = accountRestrictionReason,
        )
    }
}
