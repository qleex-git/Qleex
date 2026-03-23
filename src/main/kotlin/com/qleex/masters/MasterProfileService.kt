package com.qleex.masters

import com.qleex.auth.AccountContext
import com.qleex.bookings.NextSlotService
import com.qleex.bookings.SystemCancelReasons
import com.qleex.bookings.enums.BookingStatus
import com.qleex.bookings.recurring.RecurringBookingService
import com.qleex.bookings.recurring.enums.SeriesCancellationReason
import com.qleex.bookings.repository.BookingRepository
import com.qleex.common.exception.BusinessRuleException
import com.qleex.common.exception.NotFoundException
import com.qleex.common.outbox.DomainEvent
import com.qleex.common.outbox.ImageProcessingData
import com.qleex.common.outbox.OutboxService
import com.qleex.common.response.ErrorCode
import com.qleex.masters.dto.AddPortfolioPhotoDto
import com.qleex.masters.dto.CreateMasterServiceDto
import com.qleex.masters.dto.CreateScheduleExceptionDto
import com.qleex.masters.dto.CreateServiceVariantDto
import com.qleex.masters.dto.DayAvailabilityDto
import com.qleex.masters.dto.MasterCatalogFilters
import com.qleex.masters.dto.MasterProfileDto
import com.qleex.masters.dto.MasterProfileSummaryDto
import com.qleex.masters.dto.MasterScheduleDto
import com.qleex.masters.dto.MasterServiceDto
import com.qleex.masters.dto.MasterStatsDto
import com.qleex.masters.dto.MasterTrustDto
import com.qleex.masters.dto.PortfolioPhotoDto
import com.qleex.masters.dto.ScheduleExceptionDto
import com.qleex.masters.dto.ServiceVariantDto
import com.qleex.masters.dto.SetVacationDto
import com.qleex.masters.dto.SetVacationResultDto
import com.qleex.masters.dto.SlugCheckDto
import com.qleex.masters.dto.UpdatePortfolioPhotoDto
import com.qleex.masters.dto.UpsertMasterProfileDto
import com.qleex.masters.dto.UpsertScheduleDto
import com.qleex.masters.entity.MasterPortfolioPhoto
import com.qleex.masters.entity.MasterProfile
import com.qleex.masters.entity.MasterSchedule
import com.qleex.masters.entity.MasterScheduleException
import com.qleex.masters.entity.MasterService
import com.qleex.masters.entity.MasterSlugHistory
import com.qleex.masters.entity.ServiceVariant
import com.qleex.masters.enums.GeoSource
import com.qleex.masters.enums.ModerationStatus
import com.qleex.masters.enums.ScheduleExceptionType
import com.qleex.masters.repository.MasterPortfolioPhotoRepository
import com.qleex.masters.repository.MasterProfileRepository
import com.qleex.masters.repository.MasterScheduleExceptionRepository
import com.qleex.masters.repository.MasterScheduleRepository
import com.qleex.masters.repository.MasterServiceRepository
import com.qleex.masters.repository.MasterSlugHistoryRepository
import com.qleex.masters.repository.ServiceVariantRepository
import com.qleex.reviews.repository.ReviewRepository
import com.qleex.storage.StorageService
import com.qleex.subscriptions.SubscriptionService
import com.qleex.users.entity.User
import com.qleex.users.enums.AuthProvider
import com.qleex.users.enums.UserStatus
import com.qleex.users.repository.UserAuthIdentityRepository
import org.springframework.cache.annotation.CacheEvict
import org.springframework.cache.annotation.Cacheable
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID

@Service
class MasterProfileService(
    private val masterProfileRepository: MasterProfileRepository,
    private val masterServiceRepository: MasterServiceRepository,
    private val masterScheduleRepository: MasterScheduleRepository,
    private val masterPortfolioPhotoRepository: MasterPortfolioPhotoRepository,
    private val masterScheduleExceptionRepository: MasterScheduleExceptionRepository,
    private val serviceVariantRepository: ServiceVariantRepository,
    private val reviewRepository: ReviewRepository,
    private val outboxService: OutboxService,
    private val storageService: StorageService,
    private val subscriptionService: SubscriptionService,
    private val slugService: SlugService,
    private val slugHistoryRepository: MasterSlugHistoryRepository,
    private val bookingRepository: BookingRepository,
    private val recurringBookingService: RecurringBookingService,
    private val userAuthIdentityRepository: UserAuthIdentityRepository,
    private val nextSlotService: NextSlotService,
    private val intakeFormRepository: com.qleex.intake.repository.IntakeFormRepository,
    private val systemCancellationService: com.qleex.bookings.SystemBookingCancellationService,
    private val recurringBookingRepository: com.qleex.bookings.recurring.repository.RecurringBookingRepository,
    private val bookingOutcomeAggregator: com.qleex.analytics.BookingOutcomeAggregator,
    private val clock: Clock,
) {
    companion object {
        val SLUG_CHANGE_COOLDOWN: java.time.Duration = java.time.Duration.ofDays(7)
    }

    sealed class SlugLookupResult {
        data class Found(val dto: MasterProfileDto) : SlugLookupResult()
        data class Redirect(val newSlug: String) : SlugLookupResult()
    }

    @Cacheable("masters-list", key = "T(String).valueOf(#filters.q ?: '') + ':' + #filters.sort.name() + ':' + T(String).valueOf(#filters.city ?: 'all') + ':' + T(String).valueOf(#filters.salonId ?: 'none') + ':' + T(String).valueOf(#filters.category?.name() ?: 'all') + ':' + T(String).valueOf(#filters.priceMinKopecks ?: 'none') + ':' + T(String).valueOf(#filters.priceMaxKopecks ?: 'none') + ':' + T(String).valueOf(#filters.minRating ?: 'none') + ':' + #filters.availableToday + ':' + T(String).valueOf(#filters.today ?: 'none') + ':' + T(String).valueOf(#filters.latitude != null ? T(Math).round(#filters.latitude * 1000) : 'none') + ':' + T(String).valueOf(#filters.longitude != null ? T(Math).round(#filters.longitude * 1000) : 'none') + ':' + T(String).valueOf(#filters.radiusKm ?: 'none')")
    fun listMasters(
        filters: MasterCatalogFilters,
    ): List<MasterProfileSummaryDto> {
        val radiusMeters = if (filters.latitude != null) ((filters.radiusKm ?: 10) * 1000) else null
        val projections = masterProfileRepository.searchMasters(
            query = filters.q,
            city = filters.city,
            salonId = filters.salonId,
            sort = filters.sort.name,
            category = filters.category?.name,
            priceMinKopecks = filters.priceMinKopecks,
            priceMaxKopecks = filters.priceMaxKopecks,
            minRating = filters.minRating,
            availableToday = filters.availableToday,
            today = filters.today,
            todayDow = filters.todayDow,
            lat = filters.latitude,
            lng = filters.longitude,
            radiusMeters = radiusMeters,
        )

        val masterIds = projections.map { it.getId() }
        val serviceEntitiesByMaster = if (masterIds.isNotEmpty()) {
            masterServiceRepository.findAllByMasterIdInAndIsActiveTrue(masterIds)
                .groupBy { it.master.id!! }
        } else {
            emptyMap()
        }

        val allServiceIds = serviceEntitiesByMaster.values.flatMap { svcs -> svcs.map { it.id!! } }
        val variantEntitiesByServiceId = if (allServiceIds.isNotEmpty()) {
            serviceVariantRepository.findAllByServiceIdInAndIsActiveTrue(allServiceIds)
                .groupBy { it.service.id!! }
        } else {
            emptyMap()
        }

        val intakeFormServiceIds = if (allServiceIds.isNotEmpty()) {
            intakeFormRepository.findAllByServiceIdInAndIsActiveTrue(allServiceIds)
                .map { it.service.id!! }.toSet()
        } else {
            emptySet()
        }

        val serviceDtosByMaster = serviceEntitiesByMaster
            .mapValues { (_, services) ->
                services.sortedWith(compareBy({ it.sortOrder }, { it.name }))
                    .map { s ->
                        val variants = variantEntitiesByServiceId[s.id]
                            ?.sortedBy { it.sortOrder }
                            ?.map { ServiceVariantDto.from(it) } ?: emptyList()
                        MasterServiceDto.from(s, variants, hasIntakeForm = s.id in intakeFormServiceIds)
                    }
            }

        // Batch next-slot enrichment
        val nextSlots = if (masterIds.isNotEmpty()) {
            nextSlotService.findNextSlotBatch(
                masterIds = masterIds,
                servicesByMaster = serviceEntitiesByMaster,
                timezones = projections.associate { it.getId() to it.getTimezone() },
                vacations = projections.associate {
                    it.getId() to (it.getVacationStart() to it.getVacationEnd())
                },
                buffers = projections.associate { it.getId() to it.getBufferMinutes() },
            )
        } else {
            emptyMap()
        }

        val today = LocalDate.now(clock)
        return projections.map { projection ->
            MasterProfileSummaryDto.from(
                projection,
                serviceDtosByMaster[projection.getId()] ?: emptyList(),
                today,
                nextSlotAt = nextSlots[projection.getId()],
                distanceKm = MasterProfileSummaryDto.metersToKm(projection.getDistanceMeters()),
            )
        }
    }

    // Public endpoint: filters out REJECTED photos
    @Cacheable("master-profile", key = "#masterId")
    fun getMasterProfile(masterId: UUID): MasterProfileDto {
        val profile = masterProfileRepository.findById(masterId)
            .orElseThrow { NotFoundException("Master not found") }
        return buildProfileDto(profile, filterRejected = true)
    }

    // Master's own view: shows all photos including REJECTED
    fun getMyProfile(user: User): MasterProfileDto {
        val profile = masterProfileRepository.findByUserId(user.id!!)
            ?: throw NotFoundException("Master profile not found. Create one first.")
        return buildProfileDto(profile)
    }

    @Transactional
    @CacheEvict(value = ["masters-list", "master-profile"], allEntries = true)
    fun createProfile(user: User, dto: UpsertMasterProfileDto): MasterProfileDto {
        require(user.accountContext == AccountContext.MASTER) {
            "Master profile requires MASTER account context"
        }
        if (masterProfileRepository.findByUserId(user.id!!) != null) {
            throw BusinessRuleException("Master profile already exists")
        }
        validateGeoFields(dto)
        val slug = slugService.generateSlug(dto.displayName)
        val profile = masterProfileRepository.save(
            MasterProfile(
                user = user,
                displayName = dto.displayName,
                avatarUrl = dto.avatarUrl,
                bio = dto.bio,
                city = dto.city,
                cancellationWindowHours = dto.cancellationWindowHours ?: 24,
                timezone = dto.timezone ?: "Europe/Moscow",
                slug = slug,
                address = dto.address,
                latitude = dto.latitude,
                longitude = dto.longitude,
                geoSource = if (dto.latitude != null) (dto.geoSource ?: GeoSource.MANUAL) else null,
                geoUpdatedAt = if (dto.latitude != null) Instant.now() else null,
                socialInstagram = com.qleex.common.TextNormalizer.normalizeSocialHandle(dto.socialInstagram),
                socialTiktok = com.qleex.common.TextNormalizer.normalizeSocialHandle(dto.socialTiktok),
                minAdvanceMinutes = dto.minAdvanceMinutes ?: 120,
                maxAdvanceDays = dto.maxAdvanceDays ?: 90,
            )
        )
        updateCompleteness(profile)
        return buildProfileDto(profile)
    }

    @Transactional
    @CacheEvict(value = ["masters-list", "master-profile"], allEntries = true)
    fun updateProfile(user: User, dto: UpsertMasterProfileDto): MasterProfileDto {
        validateGeoFields(dto)
        val profile = masterProfileRepository.findByUserId(user.id!!)
            ?: throw NotFoundException("Master profile not found")
        profile.displayName = dto.displayName
        profile.avatarUrl = dto.avatarUrl
        profile.bio = dto.bio
        profile.city = dto.city
        profile.cancellationWindowHours = dto.cancellationWindowHours ?: 24
        profile.timezone = dto.timezone ?: profile.timezone
        if (dto.bufferMinutes != null) profile.bufferMinutes = dto.bufferMinutes
        profile.socialInstagram = com.qleex.common.TextNormalizer.normalizeSocialHandle(dto.socialInstagram)
        profile.socialTiktok = com.qleex.common.TextNormalizer.normalizeSocialHandle(dto.socialTiktok)
        if (dto.minAdvanceMinutes != null) profile.minAdvanceMinutes = dto.minAdvanceMinutes
        if (dto.maxAdvanceDays != null) profile.maxAdvanceDays = dto.maxAdvanceDays
        applyGeoFields(profile, dto)
        profile.updatedAt = Instant.now()
        masterProfileRepository.save(profile)
        updateCompleteness(profile)
        return buildProfileDto(profile)
    }

    @Transactional
    @CacheEvict(value = ["masters-list", "master-profile"], allEntries = true)
    fun addService(user: User, dto: CreateMasterServiceDto): MasterServiceDto {
        val profile = getMasterProfileByUser(user)
        val nextSortOrder = masterServiceRepository.findMaxSortOrderByMasterId(profile.id!!) + 1
        val service = masterServiceRepository.save(
            MasterService(
                master = profile,
                name = dto.title,
                priceKopecks = dto.price * 100,
                durationMinutes = dto.durationMinutes,
                category = dto.category,
                description = com.qleex.common.TextNormalizer.normalizeOrNull(dto.description, 500),
                sortOrder = nextSortOrder,
                autoConfirm = dto.autoConfirm,
                aftercareText = com.qleex.common.TextNormalizer.normalizeOrNull(dto.aftercareText, 1000),
            )
        )
        updateCompleteness(profile)
        return MasterServiceDto.from(service)
    }

    @Transactional
    @CacheEvict(value = ["masters-list", "master-profile"], allEntries = true)
    fun updateService(user: User, serviceId: UUID, dto: CreateMasterServiceDto): MasterServiceDto {
        val profile = getMasterProfileByUser(user)
        val service = masterServiceRepository.findByIdAndMasterId(serviceId, profile.id!!)
            ?: throw NotFoundException("Service not found")
        service.name = dto.title
        service.priceKopecks = dto.price * 100
        service.durationMinutes = dto.durationMinutes
        service.category = dto.category
        service.description = com.qleex.common.TextNormalizer.normalizeOrNull(dto.description, 500)
        service.autoConfirm = dto.autoConfirm
        service.aftercareText = com.qleex.common.TextNormalizer.normalizeOrNull(dto.aftercareText, 1000)
        masterServiceRepository.save(service)
        updateCompleteness(profile)
        return MasterServiceDto.from(service)
    }

    @Transactional
    @CacheEvict(value = ["masters-list", "master-profile"], allEntries = true)
    fun reorderServices(user: User, dto: com.qleex.masters.dto.ReorderServicesDto): List<MasterServiceDto> {
        val profile = getMasterProfileByUser(user)
        val services = masterServiceRepository.findAllByMasterIdAndIsActiveTrue(profile.id!!)
            .associateBy { it.id!! }

        if (dto.serviceIds.toSet().size != dto.serviceIds.size) {
            throw BusinessRuleException("Duplicate service IDs in reorder request")
        }
        dto.serviceIds.forEach { id ->
            if (id !in services) throw NotFoundException("Service $id not found")
        }

        dto.serviceIds.forEachIndexed { index, id ->
            services[id]!!.sortOrder = index
        }
        masterServiceRepository.saveAll(services.values)
        return services.values
            .sortedWith(compareBy({ it.sortOrder }, { it.name }))
            .map { MasterServiceDto.from(it) }
    }

    @Transactional
    @CacheEvict(value = ["masters-list", "master-profile"], allEntries = true)
    fun deleteService(user: User, serviceId: UUID, force: Boolean = false) {
        val profile = getMasterProfileByUser(user)
        val service = masterServiceRepository.findByIdAndMasterId(serviceId, profile.id!!)
            ?: throw NotFoundException("Service not found")

        // Check future bookings
        val futureBookings = bookingRepository.findFutureByServiceId(
            serviceId, listOf(BookingStatus.PENDING, BookingStatus.CONFIRMED), Instant.now(clock)
        )
        if (futureBookings.isNotEmpty() && !force) {
            throw BusinessRuleException("Невозможно скрыть услугу: есть ${futureBookings.size} предстоящих записей. Используйте force=true для отмены")
        }
        if (futureBookings.isNotEmpty()) {
            systemCancellationService.cancelBookings(futureBookings, SystemCancelReasons.SERVICE_DELETED)
        }

        service.isActive = false
        masterServiceRepository.save(service)
        serviceVariantRepository.deactivateAllByServiceId(service.id!!)
        masterPortfolioPhotoRepository.unlinkByServiceId(service.id!!)
        recurringBookingService.cancelSeriesForService(service.id!!)
        updateCompleteness(profile)
    }

    // ── Service Variants ──────────────────────────────────────────────────────

    @Transactional
    @CacheEvict(value = ["masters-list", "master-profile"], allEntries = true)
    fun createVariant(user: User, serviceId: UUID, dto: CreateServiceVariantDto): ServiceVariantDto {
        val profile = getMasterProfileByUser(user)
        val service = masterServiceRepository.findByIdAndMasterId(serviceId, profile.id!!)
            ?: throw NotFoundException("Service not found")
        if (!service.isActive) throw BusinessRuleException("Service is not active")
        if (serviceVariantRepository.countByServiceIdAndIsActiveTrue(service.id!!) >= 10)
            throw BusinessRuleException("Максимум 10 вариантов на услугу")
        val name = dto.name.trim()
        val sortOrder = serviceVariantRepository.findByServiceIdAndIsActiveTrueOrderBySortOrder(service.id!!).size
        val variant = try {
            serviceVariantRepository.save(
                ServiceVariant(
                    service = service, name = name, priceKopecks = dto.price * 100,
                    durationMinutes = dto.durationMinutes, sortOrder = sortOrder,
                )
            )
        } catch (e: org.springframework.dao.DataIntegrityViolationException) {
            throw BusinessRuleException("Вариант с таким названием уже существует")
        }
        return ServiceVariantDto.from(variant)
    }

    @Transactional
    @CacheEvict(value = ["masters-list", "master-profile"], allEntries = true)
    fun updateVariant(user: User, serviceId: UUID, variantId: UUID, dto: CreateServiceVariantDto): ServiceVariantDto {
        val profile = getMasterProfileByUser(user)
        val service = masterServiceRepository.findByIdAndMasterId(serviceId, profile.id!!)
            ?: throw NotFoundException("Service not found")
        val variant = serviceVariantRepository.findByIdAndServiceId(variantId, service.id!!)
            ?: throw NotFoundException("Variant not found")
        variant.name = dto.name.trim()
        variant.priceKopecks = dto.price * 100
        variant.durationMinutes = dto.durationMinutes
        try {
            serviceVariantRepository.save(variant)
        } catch (e: org.springframework.dao.DataIntegrityViolationException) {
            throw BusinessRuleException("Вариант с таким названием уже существует")
        }
        return ServiceVariantDto.from(variant)
    }

    @Transactional
    @CacheEvict(value = ["masters-list", "master-profile"], allEntries = true)
    fun deleteVariant(user: User, serviceId: UUID, variantId: UUID) {
        val profile = getMasterProfileByUser(user)
        val service = masterServiceRepository.findByIdAndMasterId(serviceId, profile.id!!)
            ?: throw NotFoundException("Service not found")
        val variant = serviceVariantRepository.findByIdAndServiceId(variantId, service.id!!)
            ?: throw NotFoundException("Variant not found")
        variant.isActive = false
        serviceVariantRepository.save(variant)
    }

    @Transactional
    @CacheEvict(value = ["masters-list", "master-profile"], allEntries = true)
    fun replaceSchedule(user: User, dto: UpsertScheduleDto): List<MasterScheduleDto> {
        val profile = getMasterProfileByUser(user)
        dto.slots.forEach { slot ->
            if (!slot.endTime.isAfter(slot.startTime)) {
                throw BusinessRuleException("End time must be after start time for ${slot.dayOfWeek}")
            }
        }
        masterScheduleRepository.deleteAllByMasterId(profile.id!!)
        val saved = dto.slots.map { slot ->
            masterScheduleRepository.save(
                MasterSchedule(
                    master = profile,
                    dayOfWeek = slot.dayOfWeek,
                    startTime = slot.startTime,
                    endTime = slot.endTime,
                )
            )
        }

        // Cancel recurring series that conflict with new schedule
        val activeSeries = recurringBookingRepository.findActiveByMasterId(profile.id!!)
        for (series in activeSeries) {
            val matchingSlots = dto.slots.filter { it.dayOfWeek == series.dayOfWeek }
            val fitsInSchedule = matchingSlots.any { slot ->
                val seriesEndTime = series.preferredTime.plusMinutes(series.service.durationMinutes.toLong())
                !series.preferredTime.isBefore(slot.startTime) && !seriesEndTime.isAfter(slot.endTime)
            }
            if (!fitsInSchedule) {
                recurringBookingService.cancelSeries(
                    series,
                    com.qleex.bookings.recurring.enums.SeriesCancelledBy.SYSTEM,
                    SeriesCancellationReason.SCHEDULE_CHANGED,
                )
            }
        }

        updateCompleteness(profile)
        return saved.map { MasterScheduleDto.from(it) }
    }

    @Transactional
    @CacheEvict(value = ["masters-list", "master-profile"], allEntries = true)
    fun addPortfolioPhoto(user: User, dto: AddPortfolioPhotoDto): PortfolioPhotoDto {
        val profile = getMasterProfileByUser(user)
        if (masterPortfolioPhotoRepository.countByMasterId(profile.id!!) >= 20) {
            throw BusinessRuleException("Portfolio photo limit reached (max 20)")
        }
        if (dto.storageKey != null && !storageService.verifyObjectExists(dto.storageKey)) {
            throw BusinessRuleException("File not found in storage — upload to S3 may have failed or not completed")
        }
        val linkedService = if (dto.serviceId != null) {
            val svc = masterServiceRepository.findByIdAndMasterId(dto.serviceId, profile.id!!)
                ?: throw NotFoundException("Service not found")
            if (!svc.isActive) throw BusinessRuleException("Cannot link to inactive service")
            svc
        } else {
            null
        }
        val photo = masterPortfolioPhotoRepository.save(
            MasterPortfolioPhoto(
                master = profile,
                url = dto.url,
                storageKey = dto.storageKey,
                sortOrder = dto.sortOrder,
                service = linkedService,
            )
        )
        if (dto.storageKey != null) {
            outboxService.publish(
                DomainEvent.ImageProcessingRequested(
                    aggregateId = photo.id!!,
                    data = ImageProcessingData(
                        photoId = photo.id!!,
                        storageKey = dto.storageKey,
                        masterId = profile.id!!,
                    )
                )
            )
        }
        updateCompleteness(profile)
        return PortfolioPhotoDto.from(photo)
    }

    @Transactional
    @CacheEvict(value = ["masters-list", "master-profile"], allEntries = true)
    fun updatePortfolioPhoto(user: User, photoId: UUID, dto: UpdatePortfolioPhotoDto): PortfolioPhotoDto {
        val profile = getMasterProfileByUser(user)
        val photo = masterPortfolioPhotoRepository.findByIdAndMasterId(photoId, profile.id!!)
            ?: throw NotFoundException("Photo not found")
        if (dto.serviceId != null) {
            val svc = masterServiceRepository.findByIdAndMasterId(dto.serviceId, profile.id!!)
                ?: throw NotFoundException("Service not found")
            if (!svc.isActive) throw BusinessRuleException("Cannot link to inactive service")
            photo.service = svc
        } else {
            photo.service = null
        }
        masterPortfolioPhotoRepository.save(photo)
        return PortfolioPhotoDto.from(photo)
    }

    fun getPortfolioForMaster(masterId: UUID, serviceId: UUID?): List<PortfolioPhotoDto> {
        val profile = masterProfileRepository.findById(masterId)
            .orElseThrow { NotFoundException("Master not found") }
        val photos = if (serviceId != null) {
            masterPortfolioPhotoRepository.findAllByMasterIdAndServiceIdOrderBySortOrderAsc(profile.id!!, serviceId)
        } else {
            masterPortfolioPhotoRepository.findAllByMasterIdOrderBySortOrderAsc(profile.id!!)
        }
        return photos
            .filter { it.moderationStatus != ModerationStatus.REJECTED }
            .map { PortfolioPhotoDto.from(it) }
    }

    @Transactional
    @CacheEvict(value = ["masters-list", "master-profile"], allEntries = true)
    fun deletePortfolioPhoto(user: User, photoId: UUID) {
        val profile = getMasterProfileByUser(user)
        val photo = masterPortfolioPhotoRepository.findByIdAndMasterId(photoId, profile.id!!)
            ?: throw NotFoundException("Photo not found")
        // Best-effort S3 cleanup for S3-uploaded photos
        if (photo.storageKey != null) {
            runCatching {
                storageService.deleteObject(photo.storageKey!!)
                val keyParts = PortfolioKeyParts.parse(photo.storageKey!!)
                storageService.deleteObject(keyParts.thumbKey)
                storageService.deleteObject(keyParts.mediumKey)
            }
        }
        masterPortfolioPhotoRepository.delete(photo)
        updateCompleteness(profile)
    }

    @Transactional
    @CacheEvict(value = ["masters-list", "master-profile", "master-profile-slug"], allEntries = true)
    fun updateSlug(user: User, slugRaw: String): MasterProfileDto {
        val profile = getMasterProfileByUser(user)

        if (profile.slugChangedAt != null) {
            val nextAllowed = profile.slugChangedAt!!.plus(SLUG_CHANGE_COOLDOWN)
            if (Instant.now().isBefore(nextAllowed)) {
                throw BusinessRuleException("Slug can be changed once every 7 days", ErrorCode.SLUG_COOLDOWN)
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
        profile.slugChangedAt = Instant.now()
        profile.updatedAt = Instant.now()
        masterProfileRepository.save(profile)
        return buildProfileDto(profile)
    }

    fun checkSlugAvailability(slugRaw: String, masterId: UUID): SlugCheckDto {
        val normalized = slugService.normalize(slugRaw)
        val taken = slugService.isTaken(normalized, excludeMasterId = masterId)
        val suggestion = if (taken) slugService.ensureUnique(normalized) else null
        return SlugCheckDto(available = !taken, suggestion = suggestion, normalized = normalized)
    }

    @Cacheable("master-profile-slug", key = "#slug")
    fun getBySlug(slug: String): SlugLookupResult {
        val profile = masterProfileRepository.findBySlug(slug)
        if (profile != null) {
            if (!isMasterPubliclyVisible(profile)) throw NotFoundException("Master not found")
            return SlugLookupResult.Found(buildProfileDto(profile, filterRejected = true))
        }
        // Slug resolution with historical redirects: if slug is not found among current profiles,
        // check slug history for active redirect entries. This enables clients with bookmarked old URLs
        // to be redirected to the master's current slug (controller returns 301).
        val history = slugHistoryRepository.findBySlugAndActiveTrue(slug)
        if (history != null && history.replacedBy != null) {
            val master = history.master
            if (!isMasterPubliclyVisible(master)) throw NotFoundException("Master not found")
            return SlugLookupResult.Redirect(history.replacedBy)
        }
        throw NotFoundException("Master not found")
    }

    private fun isMasterPubliclyVisible(profile: MasterProfile): Boolean = profile.isActive && profile.user.status == UserStatus.ACTIVE

    // Completeness scoring: product heuristic. Weights may evolve.
    // Any mutation affecting master public profile must call updateCompleteness().
    fun calculateCompleteness(profile: MasterProfile): Int {
        var score = 0
        if (profile.displayName.isNotBlank()) score += 10
        if (!profile.bio.isNullOrBlank()) score += 15
        if (!profile.avatarUrl.isNullOrBlank()) score += 15
        if (profile.city.isNotBlank()) score += 10
        if (masterServiceRepository.existsByMasterIdAndIsActiveTrue(profile.id!!)) score += 20
        if (masterScheduleRepository.existsByMasterId(profile.id!!)) score += 15
        if (masterPortfolioPhotoRepository.existsByMasterId(profile.id!!)) score += 15
        return score
    }

    private fun updateCompleteness(profile: MasterProfile) {
        profile.profileCompletenessPercent = calculateCompleteness(profile)
        masterProfileRepository.save(profile)
    }

    fun getMasterStats(user: User): MasterStatsDto {
        val profile = getMasterProfileByUser(user)
        val masterId = profile.id!!
        val outcome = bookingOutcomeAggregator.aggregate(
            com.qleex.analytics.AnalyticsPeriod.allTime(), masterIdFilter = masterId,
        )
        val avgRating = reviewRepository.averageRatingByMasterId(masterId)
        val reviewCount = reviewRepository.countByMasterId(masterId)
        val now = Instant.now(clock)
        val memberDays = Duration.between(profile.createdAt, now).toDays()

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
        )
    }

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

    // ── Schedule Exceptions ────────────────────────────────────────────────

    fun getScheduleExceptions(user: User): List<ScheduleExceptionDto> {
        val profile = getMasterProfileByUser(user)
        return masterScheduleExceptionRepository.findAllByMasterId(profile.id!!)
            .map { ScheduleExceptionDto.from(it) }
    }

    @Transactional
    @CacheEvict(value = ["masters-list", "master-profile"], allEntries = true)
    fun upsertScheduleException(user: User, dto: CreateScheduleExceptionDto): ScheduleExceptionDto {
        val profile = getMasterProfileByUser(user)

        // Validate: no past dates
        val today = LocalDate.now(clock.withZone(ZoneId.of(profile.timezone)))
        if (dto.date.isBefore(today)) {
            throw BusinessRuleException("Cannot create exception for a past date")
        }

        // Validate: max 365 exceptions
        val count = masterScheduleExceptionRepository.countByMasterId(profile.id!!)
        val existing = masterScheduleExceptionRepository.findByMasterIdAndExceptionDate(profile.id!!, dto.date)
        if (existing == null && count >= 365) {
            throw BusinessRuleException("Maximum 365 schedule exceptions allowed")
        }

        // Validate CUSTOM_HOURS
        if (dto.type == ScheduleExceptionType.CUSTOM_HOURS) {
            if (dto.startTime == null || dto.endTime == null) {
                throw BusinessRuleException("Start time and end time are required for custom hours")
            }
            if (!dto.endTime.isAfter(dto.startTime)) {
                throw BusinessRuleException("End time must be after start time")
            }
            if (java.time.Duration.between(dto.startTime, dto.endTime).toMinutes() < 30) {
                throw BusinessRuleException("Custom hours window must be at least 30 minutes")
            }
        }

        // Validate note length
        if (dto.note != null && dto.note.length > 200) {
            throw BusinessRuleException("Note must not exceed 200 characters")
        }

        // Upsert: delete existing if present, then insert
        if (existing != null) {
            masterScheduleExceptionRepository.delete(existing)
        }

        val exception = masterScheduleExceptionRepository.save(
            MasterScheduleException(
                master = profile,
                exceptionDate = dto.date,
                type = dto.type,
                startTime = if (dto.type == ScheduleExceptionType.CUSTOM_HOURS) dto.startTime else null,
                endTime = if (dto.type == ScheduleExceptionType.CUSTOM_HOURS) dto.endTime else null,
                note = dto.note?.trim()?.takeIf { it.isNotBlank() },
            )
        )
        return ScheduleExceptionDto.from(exception)
    }

    @Transactional
    @CacheEvict(value = ["masters-list", "master-profile"], allEntries = true)
    fun deleteScheduleException(user: User, exceptionId: UUID) {
        val profile = getMasterProfileByUser(user)
        val deleted = masterScheduleExceptionRepository.deleteByMasterIdAndId(profile.id!!, exceptionId)
        if (deleted == 0L) throw NotFoundException("Schedule exception not found")
    }

    // ── Vacation ────────────────────────────────────────────────────────────

    @Transactional
    @CacheEvict(value = ["masters-list", "master-profile"], allEntries = true)
    fun setVacation(user: User, dto: SetVacationDto): SetVacationResultDto {
        val profile = getMasterProfileByUser(user)

        // Clear vacation
        if (dto.vacationStart == null && dto.vacationEnd == null) {
            profile.vacationStart = null
            profile.vacationEnd = null
            profile.updatedAt = Instant.now()
            masterProfileRepository.save(profile)
            return SetVacationResultDto(profile = buildProfileDto(profile), affectedBookingsCount = 0)
        }

        if (dto.vacationStart == null || dto.vacationEnd == null) {
            throw BusinessRuleException("Both vacationStart and vacationEnd must be provided, or both null to clear")
        }
        if (dto.vacationEnd.isBefore(dto.vacationStart)) {
            throw BusinessRuleException("Vacation end must not be before start")
        }

        profile.vacationStart = dto.vacationStart
        profile.vacationEnd = dto.vacationEnd
        profile.updatedAt = Instant.now()
        masterProfileRepository.save(profile)

        // Auto-cancel affected bookings in vacation range
        val zone = try { ZoneId.of(profile.timezone) } catch (_: Exception) { ZoneId.of("UTC") }
        val rangeStart = dto.vacationStart.atStartOfDay(zone).toInstant()
        val rangeEnd = dto.vacationEnd.plusDays(1).atStartOfDay(zone).toInstant()
        val affected = bookingRepository.findFutureInRange(
            profile.id!!, listOf(BookingStatus.PENDING, BookingStatus.CONFIRMED), rangeStart, rangeEnd
        )
        val cancelledIds = systemCancellationService.cancelBookings(affected, SystemCancelReasons.VACATION)

        return SetVacationResultDto(
            profile = buildProfileDto(profile),
            affectedBookingsCount = affected.size,
            cancelledBookingIds = cancelledIds,
        )
    }

    // ── Public Availability ─────────────────────────────────────────────────

    fun getPublicAvailability(masterId: UUID, from: LocalDate, to: LocalDate): List<DayAvailabilityDto> {
        val master = masterProfileRepository.findById(masterId)
            .orElseThrow { NotFoundException("Master not found") }

        val maxDays = 90L
        if (java.time.temporal.ChronoUnit.DAYS.between(from, to) > maxDays) {
            throw BusinessRuleException("Maximum range is $maxDays days")
        }

        val schedules = masterScheduleRepository.findAllByMasterId(master.id!!)
        val exceptions = masterScheduleExceptionRepository
            .findAllByMasterIdAndExceptionDateBetween(master.id!!, from, to)
            .associateBy { it.exceptionDate }

        val result = mutableListOf<DayAvailabilityDto>()
        var date = from
        while (!date.isAfter(to)) {
            val dayOfWeek = com.qleex.masters.enums.DayOfWeek.valueOf(date.dayOfWeek.name)
            val dailySchedules = schedules.filter { it.dayOfWeek == dayOfWeek }
            val exception = exceptions[date]

            val availability = resolveDayAvailability(master, date, dailySchedules, exception)
            val status = if (availability.available) DayAvailabilityDto.DayStatus.OPEN else DayAvailabilityDto.DayStatus.CLOSED
            result.add(DayAvailabilityDto(date = date, status = status))
            date = date.plusDays(1)
        }
        return result
    }

    // ── onVacation helper ───────────────────────────────────────────────────

    fun isOnVacation(master: MasterProfile): Boolean {
        val today = LocalDate.now(clock.withZone(ZoneId.of(master.timezone)))
        return master.vacationStart != null && master.vacationEnd != null &&
            !today.isBefore(master.vacationStart) && !today.isAfter(master.vacationEnd)
    }

    private fun validateGeoFields(dto: UpsertMasterProfileDto) {
        val hasLat = dto.latitude != null
        val hasLng = dto.longitude != null
        require(hasLat == hasLng) { "latitude and longitude must be both set or both null" }
        if (dto.latitude != null) {
            require(dto.latitude in -90.0..90.0) { "latitude must be between -90 and 90" }
            require(dto.longitude!! in -180.0..180.0) { "longitude must be between -180 and 180" }
        }
    }

    private fun applyGeoFields(profile: MasterProfile, dto: UpsertMasterProfileDto) {
        profile.address = dto.address

        val hasLat = dto.latitude != null
        if (hasLat) {
            profile.latitude = dto.latitude
            profile.longitude = dto.longitude
            profile.geoSource = dto.geoSource ?: GeoSource.MANUAL
            profile.geoUpdatedAt = Instant.now()
        } else if (dto.address == null) {
            // Explicit clear: both address and coordinates null → clear all geo
            profile.latitude = null
            profile.longitude = null
            profile.geoSource = null
            profile.geoUpdatedAt = null
        }
        // If address != null but lat/lng null → address updated, coordinates preserved
    }

    fun getMasterProfileByUser(user: User): MasterProfile =
        masterProfileRepository.findByUserId(user.id!!)
            ?: throw NotFoundException("Master profile not found")

    fun getMasterProfileEntity(masterId: UUID): MasterProfile {
        val profile = masterProfileRepository.findById(masterId)
            .orElseThrow { NotFoundException("Master not found") }
        if (!profile.isActive) throw NotFoundException("Master not found")
        return profile
    }

    fun buildProfileDto(profile: MasterProfile, filterRejected: Boolean = false): MasterProfileDto {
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
        // Moderation policy: public surfaces (getMasterProfile, getBySlug) never expose REJECTED
        // portfolio photos. Master's own view (getMyProfile) intentionally includes them so the
        // master can see moderation results and re-upload if needed.
        val portfolio = (if (filterRejected) allPhotos.filter { it.moderationStatus != ModerationStatus.REJECTED } else allPhotos)
            .map { PortfolioPhotoDto.from(it) }
        val avgRating = reviewRepository.averageRatingByMasterId(profile.id!!)
        val reviewCount = reviewRepository.countByMasterId(profile.id!!)
        val isPremium = subscriptionService.isPremiumMaster(profile.id!!)
        val hasVerifiedPhone = userAuthIdentityRepository.existsByUserIdAndProviderAndAccountContext(
            profile.user.id!!, AuthProvider.PHONE, AccountContext.MASTER
        )
        val trust = getMasterTrust(profile)
        return MasterProfileDto.from(
            profile, services, schedule, portfolio, avgRating, reviewCount, isPremium,
            hasVerifiedPhone = hasVerifiedPhone,
            trust = trust,
            profileCompleteness = profile.profileCompletenessPercent,
            onVacation = isOnVacation(profile),
            favoritesCount = profile.favoritesCount,
        )
    }
}
