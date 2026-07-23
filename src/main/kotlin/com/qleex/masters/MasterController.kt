package com.qleex.masters

import com.qleex.bookings.AnyMasterSlotService
import com.qleex.bookings.NextSlotService
import com.qleex.bookings.SlotAvailabilityService
import com.qleex.bookings.dto.AnyMasterSlotDto
import com.qleex.bookings.dto.SlotDto
import com.qleex.common.config.CityRegistry
import com.qleex.common.exception.BusinessRuleException
import com.qleex.common.response.ApiResponse
import com.qleex.common.time.safeZoneId
import com.qleex.favorites.FavoriteService
import com.qleex.favorites.ViewerContextDto
import com.qleex.masters.dto.AddPortfolioPhotoDto
import com.qleex.masters.dto.CityAvailability
import com.qleex.masters.dto.CityDto
import com.qleex.masters.dto.CityManifestDto
import com.qleex.masters.dto.CreateMasterServiceDto
import com.qleex.masters.dto.CreateScheduleExceptionDto
import com.qleex.masters.dto.CreateServiceVariantDto
import com.qleex.masters.dto.DayAvailabilityDto
import com.qleex.masters.dto.DeclareTaxStatusDto
import com.qleex.masters.dto.FeeStatusDto
import com.qleex.masters.dto.MasterCatalogFilters
import com.qleex.masters.dto.MasterCatalogPage
import com.qleex.masters.dto.MasterProfileDto
import com.qleex.masters.dto.MasterProfileSummaryDto
import com.qleex.masters.dto.MasterScheduleDto
import com.qleex.masters.dto.MasterServiceDto
import com.qleex.masters.dto.MasterStatsDto
import com.qleex.masters.dto.PortfolioPhotoDto
import com.qleex.masters.dto.ReorderServicesDto
import com.qleex.masters.dto.ScheduleExceptionDto
import com.qleex.masters.dto.ServiceVariantDto
import com.qleex.masters.dto.SetBufferDto
import com.qleex.masters.dto.SetMaxBookingsPerDayDto
import com.qleex.masters.dto.SetSlotStepDto
import com.qleex.masters.dto.SetVacationDto
import com.qleex.masters.dto.SetVacationResultDto
import com.qleex.masters.dto.SlugCheckDto
import com.qleex.masters.dto.UpdatePortfolioPhotoDto
import com.qleex.masters.dto.UpdateSlugDto
import com.qleex.masters.dto.UpsertMasterProfileDto
import com.qleex.masters.dto.UpsertScheduleDto
import com.qleex.masters.enums.MasterSort
import com.qleex.masters.enums.ServiceCategory
import com.qleex.masters.enums.TimeOfDay
import com.qleex.payments.PaymentQueryService
import com.qleex.payments.dto.EarningsDto
import com.qleex.payments.dto.RevenueByDayDto
import com.qleex.users.entity.User
import jakarta.validation.Valid
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.security.access.prepost.PreAuthorize
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.web.bind.annotation.DeleteMapping
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.PutMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController
import java.time.Clock
import java.time.LocalDate
import java.util.UUID

@RestController
class MasterController(
    private val masterProfileService: MasterProfileService,
    private val masterCatalogService: MasterCatalogService,
    private val masterServiceCrudService: MasterServiceCrudService,
    private val masterPortfolioService: MasterPortfolioService,
    private val masterProfileLifecycleService: MasterProfileLifecycleService,
    private val masterScheduleCommandService: MasterScheduleCommandService,
    private val masterAvailabilityQueryService: MasterAvailabilityQueryService,
    private val masterTaxStatusService: MasterTaxStatusService,
    private val slotAvailabilityService: SlotAvailabilityService,
    private val nextSlotService: NextSlotService,
    private val anyMasterSlotService: AnyMasterSlotService,
    private val paymentQueryService: PaymentQueryService,
    private val csvExportService: com.qleex.payments.CsvExportService,
    private val favoriteService: FavoriteService,
    private val qrCodeService: QrCodeService,
    private val clock: Clock,
) {
    // ── Public endpoints ──────────────────────────────────────────────────────

    /**
     * Canonical city manifest — the single source of truth the frontend seeds
     * `FALLBACK_CITIES` from (kills the documented code-vs-code drift). DB-free
     * + cacheable; carries `geonameId` and no supply counts. Sorted by priority.
     */
    @GetMapping("/api/v1/public/cities/manifest")
    fun getCityManifest(): ResponseEntity<ApiResponse<List<CityManifestDto>>> {
        val dtos = CityRegistry.cities
            .sortedBy { it.priority }
            .map { CityManifestDto.from(it) }
        return ResponseEntity.ok(ApiResponse.success(dtos))
    }

    @GetMapping("/api/v1/public/cities")
    fun getCities(): ResponseEntity<ApiResponse<List<CityDto>>> {
        val dtos = CityRegistry.cities
            .sortedBy { it.priority }
            .map { city ->
                val count = masterCatalogService.countActiveMastersInCity(city.name)
                val availability = if (count > 0) CityAvailability.SUPPORTED_WITH_SUPPLY else CityAvailability.SUPPORTED_NO_SUPPLY
                CityDto(
                    city.id,
                    city.name,
                    city.namePrepositional,
                    city.slug,
                    city.timezone,
                    city.region,
                    city.priority <= CityRegistry.POPULAR_PRIORITY_THRESHOLD,
                    count,
                    availability,
                )
            }
        return ResponseEntity.ok(ApiResponse.success(dtos))
    }

    @GetMapping("/api/v1/public/masters")
    fun listMasters(
        @RequestParam(required = false) city: String?,
        @RequestParam(required = false) salonId: UUID?,
        @RequestParam(required = false) q: String?,
        @RequestParam(required = false, defaultValue = "DEFAULT") sort: MasterSort,
        @RequestParam(required = false) category: ServiceCategory?,
        @RequestParam(required = false) priceMin: Int?,
        @RequestParam(required = false) priceMax: Int?,
        @RequestParam(required = false) minRating: Double?,
        @RequestParam(required = false) availableToday: Boolean?,
        @RequestParam(required = false) latitude: Double?,
        @RequestParam(required = false) longitude: Double?,
        @RequestParam(required = false) radiusKm: Int?,
        @RequestParam(required = false) bbox: String?,
        @RequestParam(required = false) specialization: String?,
        // Moscow-market district / metro chips (see PublicLocationController for the
        // selectable option lists). Filters masters whose point falls within the
        // named landmark radius.
        @RequestParam(required = false) district: String?,
        @RequestParam(required = false) metro: String?,
        // Явный opt-in ярусной (авито-стиль) выдачи — ставят ТОЛЬКО чипы
        // «Популярные услуги» на главной. Без него q+category остаются строгим
        // AND (поиск внутри категории из каталога/топбара не меняет семантику).
        @RequestParam(required = false, defaultValue = "false") tiered: Boolean,
    ): ResponseEntity<ApiResponse<List<MasterProfileSummaryDto>>> {
        val filters = MasterCatalogFilters.from(
            city = city, salonId = salonId, q = q, sort = sort, category = category,
            priceMin = priceMin, priceMax = priceMax, minRating = minRating,
            availableToday = availableToday, clock = clock,
            latitude = latitude, longitude = longitude, radiusKm = radiusKm,
            bbox = com.qleex.masters.dto.BoundingBox.parse(bbox),
            specialization = specialization,
            tiered = tiered,
            district = district, metro = metro,
        )
        return ResponseEntity.ok(ApiResponse.success(masterCatalogService.listMasters(filters)))
    }

    /**
     * Slot-accurate availability catalog: masters with a real free slot on
     * [availableDate], optionally within [timesOfDay] windows (csv, e.g.
     * `morning,evening`). Paginated via [page]/[size]. Returns a
     * [MasterCatalogPage] (distinct from the plain `/masters` list). Behind the
     * `masters-availability` feature flag server-side — disabled → returns the
     * plain catalog wrapped as one page.
     */
    @GetMapping("/api/v1/public/masters/availability")
    fun listMastersByAvailability(
        @RequestParam(required = false) city: String?,
        @RequestParam(required = false) salonId: UUID?,
        @RequestParam(required = false) q: String?,
        @RequestParam(required = false, defaultValue = "DEFAULT") sort: MasterSort,
        @RequestParam(required = false) category: ServiceCategory?,
        @RequestParam(required = false) priceMin: Int?,
        @RequestParam(required = false) priceMax: Int?,
        @RequestParam(required = false) minRating: Double?,
        @RequestParam(required = false) latitude: Double?,
        @RequestParam(required = false) longitude: Double?,
        @RequestParam(required = false) radiusKm: Int?,
        @RequestParam(required = false) bbox: String?,
        @RequestParam(required = false) district: String?,
        @RequestParam(required = false) metro: String?,
        @RequestParam availableDate: LocalDate,
        @RequestParam(required = false) timesOfDay: String?,
        @RequestParam(required = false, defaultValue = "0") page: Int,
        @RequestParam(required = false, defaultValue = "20") size: Int,
    ): ResponseEntity<ApiResponse<MasterCatalogPage>> {
        // Bound the date to [today, +90d] — matches the frontend calendar horizon
        // and the per-master availability range; rejects past-date cache pollution.
        val today = LocalDate.now(clock)
        if (availableDate.isBefore(today) || availableDate.isAfter(today.plusDays(90))) {
            throw BusinessRuleException("availableDate must be within the next 90 days")
        }
        val filters = MasterCatalogFilters.from(
            city = city, salonId = salonId, q = q, sort = sort, category = category,
            priceMin = priceMin, priceMax = priceMax, minRating = minRating,
            availableToday = null, clock = clock,
            latitude = latitude, longitude = longitude, radiusKm = radiusKm,
            bbox = com.qleex.masters.dto.BoundingBox.parse(bbox),
            availableDate = availableDate,
            timesOfDay = TimeOfDay.parseCsv(timesOfDay),
            district = district, metro = metro,
        )
        val result = masterCatalogService.listMastersByAvailability(
            filters,
            page = page.coerceAtLeast(0),
            size = size.coerceIn(1, 50),
        )
        return ResponseEntity.ok(ApiResponse.success(result))
    }

    @GetMapping("/api/v1/public/masters/{masterId}")
    fun getMaster(
        @PathVariable masterId: UUID,
    ): ResponseEntity<ApiResponse<MasterProfileDto>> =
        ResponseEntity.ok(ApiResponse.success(masterCatalogService.getMasterProfile(masterId)))

    @GetMapping("/api/v1/public/masters/by-slug/{slug}")
    fun getMasterBySlug(@PathVariable slug: String): ResponseEntity<*> = when (val result = masterCatalogService.getBySlug(slug)) {
        is MasterCatalogService.SlugLookupResult.Found ->
            ResponseEntity.ok(ApiResponse.success(result.dto))
        is MasterCatalogService.SlugLookupResult.Redirect ->
            ResponseEntity.status(HttpStatus.MOVED_PERMANENTLY)
                .header("Location", "/api/v1/public/masters/by-slug/${result.newSlug}")
                .body(ApiResponse.success(mapOf("slug" to result.newSlug)))
    }

    @GetMapping("/api/v1/public/masters/{masterId}/slots")
    fun getAvailableSlots(
        @PathVariable masterId: UUID,
        @RequestParam date: LocalDate,
        @RequestParam(required = false) serviceId: UUID?,
        @RequestParam(required = false) serviceIds: List<UUID>?,
        @RequestParam(required = false) variantId: UUID?,
    ): ResponseEntity<ApiResponse<List<SlotDto>>> {
        if (serviceId != null && !serviceIds.isNullOrEmpty()) {
            throw BusinessRuleException("Provide serviceId or serviceIds, not both")
        }
        val resolved = serviceIds ?: listOfNotNull(serviceId)
        if (resolved.isEmpty()) throw BusinessRuleException("At least one serviceId is required")
        return ResponseEntity.ok(ApiResponse.success(slotAvailabilityService.getAvailableSlots(masterId, date, resolved, variantId)))
    }

    @GetMapping("/api/v1/public/masters/{masterId}/availability")
    fun getPublicAvailability(
        @PathVariable masterId: UUID,
        @RequestParam from: LocalDate,
        @RequestParam to: LocalDate,
    ): ResponseEntity<ApiResponse<List<DayAvailabilityDto>>> =
        ResponseEntity.ok(ApiResponse.success(masterAvailabilityQueryService.getPublicAvailability(masterId, from, to)))

    @GetMapping("/api/v1/public/masters/{masterId}/qr", produces = ["image/png"])
    fun getMasterQr(@PathVariable masterId: UUID): ResponseEntity<ByteArray> {
        val profile = masterProfileService.getMasterProfileEntity(masterId)
        val png = qrCodeService.generateQrPng(profile)
        return ResponseEntity.ok()
            .header("Content-Type", "image/png")
            .header("Cache-Control", "public, max-age=86400")
            .body(png)
    }

    @GetMapping("/api/v1/public/masters/{masterId}/next-slot")
    fun getNextSlot(
        @PathVariable masterId: UUID,
        @RequestParam(required = false) serviceId: UUID?,
    ): ResponseEntity<ApiResponse<SlotDto?>> =
        ResponseEntity.ok(ApiResponse.success(nextSlotService.findNextSlot(masterId, serviceId)))

    @GetMapping("/api/v1/public/slots/any-master")
    fun getAnyMasterSlots(
        @RequestParam category: ServiceCategory,
        @RequestParam date: LocalDate,
        @RequestParam(required = false) city: String?,
    ): ResponseEntity<ApiResponse<List<AnyMasterSlotDto>>> =
        ResponseEntity.ok(ApiResponse.success(anyMasterSlotService.findSlots(category, date, city)))

    // ── Master self-management ────────────────────────────────────────────────

    @GetMapping("/api/v1/app/masters/me/earnings")
    @PreAuthorize("hasRole('MASTER')")
    fun getEarnings(
        @AuthenticationPrincipal user: User,
        @RequestParam from: LocalDate,
        @RequestParam to: LocalDate,
    ): ResponseEntity<ApiResponse<EarningsDto>> {
        require(!from.isAfter(to)) { "'from' must not be after 'to'" }
        val master = masterProfileService.getMasterProfileByUser(user)
        val zone = safeZoneId(master.timezone)
        val fromInstant = from.atStartOfDay(zone).toInstant()
        val toInstant = to.plusDays(1).atStartOfDay(zone).toInstant()
        return ResponseEntity.ok(ApiResponse.success(paymentQueryService.getEarnings(master.id!!, fromInstant, toInstant)))
    }

    @GetMapping("/api/v1/app/masters/me/earnings/daily")
    @PreAuthorize("hasRole('MASTER')")
    fun getEarningsDaily(
        @AuthenticationPrincipal user: User,
        @RequestParam from: LocalDate,
        @RequestParam to: LocalDate,
    ): ResponseEntity<ApiResponse<List<RevenueByDayDto>>> {
        require(!from.isAfter(to)) { "'from' must not be after 'to'" }
        require(java.time.temporal.ChronoUnit.DAYS.between(from, to) <= 365) { "Period must not exceed 365 days" }
        val master = masterProfileService.getMasterProfileByUser(user)
        val zone = safeZoneId(master.timezone)
        val fromInstant = from.atStartOfDay(zone).toInstant()
        val toInstant = to.plusDays(1).atStartOfDay(zone).toInstant()
        return ResponseEntity.ok(ApiResponse.success(paymentQueryService.getDailyRevenue(master.id!!, fromInstant, toInstant, master.timezone)))
    }

    @GetMapping("/api/v1/app/masters/me/earnings/export")
    @PreAuthorize("hasRole('MASTER')")
    fun exportEarnings(
        @AuthenticationPrincipal user: User,
        @RequestParam from: LocalDate,
        @RequestParam to: LocalDate,
    ): ResponseEntity<ByteArray> {
        require(!from.isAfter(to)) { "'from' must not be after 'to'" }
        require(java.time.temporal.ChronoUnit.DAYS.between(from, to) <= 365) { "Period must not exceed 365 days" }
        val master = masterProfileService.getMasterProfileByUser(user)
        val zone = safeZoneId(master.timezone)
        val fromInstant = from.atStartOfDay(zone).toInstant()
        val toInstant = to.plusDays(1).atStartOfDay(zone).toInstant()
        val csv = csvExportService.export(user, master.id!!, fromInstant, toInstant, master.timezone)
        val filename = "earnings_${from}_$to.csv"
        return ResponseEntity.ok()
            .header("Content-Type", "text/csv; charset=UTF-8")
            .header("Content-Disposition", "attachment; filename=\"$filename\"; filename*=UTF-8''$filename")
            .header("Cache-Control", "no-store, private")
            .body(csv)
    }

    @GetMapping("/api/v1/app/masters/me/stats")
    @PreAuthorize("hasRole('MASTER')")
    fun getMyStats(
        @AuthenticationPrincipal user: User,
    ): ResponseEntity<ApiResponse<MasterStatsDto>> =
        ResponseEntity.ok(ApiResponse.success(masterProfileService.getMasterStats(user)))

    @GetMapping("/api/v1/app/masters/me")
    @PreAuthorize("hasRole('MASTER')")
    fun getMyProfile(
        @AuthenticationPrincipal user: User,
    ): ResponseEntity<ApiResponse<MasterProfileDto>> =
        ResponseEntity.ok(ApiResponse.success(masterProfileService.getMyProfile(user)))

    @GetMapping("/api/v1/app/masters/me/fee-status")
    @PreAuthorize("hasRole('MASTER')")
    fun getMyFeeStatus(
        @AuthenticationPrincipal user: User,
    ): ResponseEntity<ApiResponse<FeeStatusDto>> =
        ResponseEntity.ok(ApiResponse.success(masterProfileService.getFeeStatus(user)))

    @PostMapping("/api/v1/app/masters/me")
    @PreAuthorize("hasRole('MASTER')")
    fun createProfile(
        @AuthenticationPrincipal user: User,
        @Valid @RequestBody dto: UpsertMasterProfileDto,
    ): ResponseEntity<ApiResponse<MasterProfileDto>> =
        ResponseEntity.status(HttpStatus.CREATED)
            .body(ApiResponse.success(masterProfileService.createProfile(user, dto)))

    @PutMapping("/api/v1/app/masters/me")
    @PreAuthorize("hasRole('MASTER')")
    fun updateProfile(
        @AuthenticationPrincipal user: User,
        @Valid @RequestBody dto: UpsertMasterProfileDto,
    ): ResponseEntity<ApiResponse<MasterProfileDto>> =
        ResponseEntity.ok(ApiResponse.success(masterProfileService.updateProfile(user, dto)))

    /**
     * Targeted buffer-only update. The schedule page used to send a partial
     * UpsertMasterProfileDto through the full-replace PUT above, which wiped
     * address/geo/socials/specialization. This endpoint mutates ONLY
     * bufferMinutes. Mirrors the salon-master /buffer endpoint.
     */
    @PutMapping("/api/v1/app/masters/me/buffer")
    @PreAuthorize("hasRole('MASTER')")
    fun updateBuffer(
        @AuthenticationPrincipal user: User,
        @Valid @RequestBody dto: SetBufferDto,
    ): ResponseEntity<ApiResponse<MasterProfileDto>> =
        ResponseEntity.ok(ApiResponse.success(masterProfileService.updateBufferMinutes(user, dto.bufferMinutes)))

    /**
     * Feature #13 — targeted anti-burnout daily-cap update. Like /buffer, mutates ONLY
     * maxBookingsPerDay so the schedule page's cap control never clobbers the rest of
     * the profile. `0` = no limit (stored NULL); `1..50` = the cap.
     */
    @PutMapping("/api/v1/app/masters/me/max-bookings-per-day")
    @PreAuthorize("hasRole('MASTER')")
    fun updateMaxBookingsPerDay(
        @AuthenticationPrincipal user: User,
        @Valid @RequestBody dto: SetMaxBookingsPerDayDto,
    ): ResponseEntity<ApiResponse<MasterProfileDto>> =
        ResponseEntity.ok(ApiResponse.success(masterProfileService.updateMaxBookingsPerDay(user, dto.maxBookingsPerDay)))

    /**
     * Targeted «шаг записи» (slot cadence) update. Same reason as /buffer above: the
     * schedule page — where the master looks for this control, next to the buffer and the
     * daily cap — must be able to set the step without sending a partial
     * UpsertMasterProfileDto through the full-replace PUT, which wiped
     * address/geo/socials/specialization. Mutates ONLY slotStepMinutes.
     *
     * Unlike the full-replace PUT (where a null slotStepMinutes means "field omitted,
     * keep as is"), here the field is REQUIRED — the endpoint is called precisely to set
     * it, so null is rejected rather than silently ignored (see [SetSlotStepDto]).
     *
     * Also carries «тип слотов» (`slotType`), which is OPTIONAL and preserve-on-omit.
     * It lives here rather than on a `/slot-type` sibling because step and type are one
     * control group — they are read together, changed together, and a type-only endpoint
     * that could not see the step would reintroduce partial-write ambiguity. Bodies sent
     * before the type existed (`{"slotStepMinutes":30}`) remain valid and leave the type
     * untouched.
     */
    @PutMapping("/api/v1/app/masters/me/slot-step")
    @PreAuthorize("hasRole('MASTER')")
    fun updateSlotStep(
        @AuthenticationPrincipal user: User,
        @Valid @RequestBody dto: SetSlotStepDto,
    ): ResponseEntity<ApiResponse<MasterProfileDto>> =
        ResponseEntity.ok(
            ApiResponse.success(masterProfileService.updateSlotStepMinutes(user, dto.slotStepMinutes!!, dto.slotType)),
        )

    /** «Тип графика» (Feature 4) — weekly grid ↔ cyclic shift rotation. Targeted, like slot-step. */
    @PutMapping("/api/v1/app/masters/me/schedule-config")
    @PreAuthorize("hasRole('MASTER')")
    fun updateScheduleConfig(
        @AuthenticationPrincipal user: User,
        @Valid @RequestBody dto: com.qleex.masters.dto.SetScheduleConfigDto,
    ): ResponseEntity<ApiResponse<MasterProfileDto>> =
        ResponseEntity.ok(ApiResponse.success(masterProfileService.updateScheduleConfig(user, dto)))

    /**
     * Sprint 4 — master signup wizard step «выбор формы регистрации».
     * Once set, change requires admin approval (см. MasterTaxStatusService).
     * 422-ФЗ + ЗоЗПП ст.10 + booking pre-confirm disclosure (commit c88c330).
     */
    @PostMapping("/api/v1/app/masters/me/tax-status")
    @PreAuthorize("hasRole('MASTER')")
    fun declareTaxStatus(
        @AuthenticationPrincipal user: User,
        @Valid @RequestBody dto: DeclareTaxStatusDto,
        request: jakarta.servlet.http.HttpServletRequest,
    ): ResponseEntity<ApiResponse<MasterProfileDto>> =
        ResponseEntity.ok(ApiResponse.success(masterTaxStatusService.declareTaxStatus(user, dto, request)))

    @PostMapping("/api/v1/app/masters/me/services")
    @PreAuthorize("hasRole('MASTER')")
    fun addService(
        @AuthenticationPrincipal user: User,
        @Valid @RequestBody dto: CreateMasterServiceDto,
    ): ResponseEntity<ApiResponse<MasterServiceDto>> =
        ResponseEntity.status(HttpStatus.CREATED)
            .body(ApiResponse.success(masterServiceCrudService.addService(user, dto)))

    @PutMapping("/api/v1/app/masters/me/services/{serviceId}")
    @PreAuthorize("hasRole('MASTER')")
    fun updateService(
        @AuthenticationPrincipal user: User,
        @PathVariable serviceId: UUID,
        @Valid @RequestBody dto: CreateMasterServiceDto,
    ): ResponseEntity<ApiResponse<MasterServiceDto>> =
        ResponseEntity.ok(ApiResponse.success(masterServiceCrudService.updateService(user, serviceId, dto)))

    @DeleteMapping("/api/v1/app/masters/me/services/{serviceId}")
    @PreAuthorize("hasRole('MASTER')")
    fun deleteService(
        @AuthenticationPrincipal user: User,
        @PathVariable serviceId: UUID,
        @RequestParam(defaultValue = "false") force: Boolean,
    ): ResponseEntity<ApiResponse<Unit>> {
        masterServiceCrudService.deleteService(user, serviceId, force)
        return ResponseEntity.ok(ApiResponse.success(Unit))
    }

    // ── Service Variants ─────────────────────────────────────────────────────

    @PostMapping("/api/v1/app/masters/me/services/{serviceId}/variants")
    @PreAuthorize("hasRole('MASTER')")
    fun createVariant(
        @AuthenticationPrincipal user: User,
        @PathVariable serviceId: UUID,
        @Valid @RequestBody dto: CreateServiceVariantDto,
    ): ResponseEntity<ApiResponse<ServiceVariantDto>> =
        ResponseEntity.status(HttpStatus.CREATED)
            .body(ApiResponse.success(masterServiceCrudService.createVariant(user, serviceId, dto)))

    @PutMapping("/api/v1/app/masters/me/services/{serviceId}/variants/{variantId}")
    @PreAuthorize("hasRole('MASTER')")
    fun updateVariant(
        @AuthenticationPrincipal user: User,
        @PathVariable serviceId: UUID,
        @PathVariable variantId: UUID,
        @Valid @RequestBody dto: CreateServiceVariantDto,
    ): ResponseEntity<ApiResponse<ServiceVariantDto>> =
        ResponseEntity.ok(ApiResponse.success(masterServiceCrudService.updateVariant(user, serviceId, variantId, dto)))

    @DeleteMapping("/api/v1/app/masters/me/services/{serviceId}/variants/{variantId}")
    @PreAuthorize("hasRole('MASTER')")
    fun deleteVariant(
        @AuthenticationPrincipal user: User,
        @PathVariable serviceId: UUID,
        @PathVariable variantId: UUID,
    ): ResponseEntity<ApiResponse<Unit>> {
        masterServiceCrudService.deleteVariant(user, serviceId, variantId)
        return ResponseEntity.ok(ApiResponse.success(Unit))
    }

    @PutMapping("/api/v1/app/masters/me/services/reorder")
    @PreAuthorize("hasRole('MASTER')")
    fun reorderServices(
        @AuthenticationPrincipal user: User,
        @Valid @RequestBody dto: ReorderServicesDto,
    ): ResponseEntity<ApiResponse<List<MasterServiceDto>>> =
        ResponseEntity.ok(ApiResponse.success(masterServiceCrudService.reorderServices(user, dto)))

    @PutMapping("/api/v1/app/masters/me/schedule")
    @PreAuthorize("hasRole('MASTER')")
    fun replaceSchedule(
        @AuthenticationPrincipal user: User,
        @Valid @RequestBody dto: UpsertScheduleDto,
    ): ResponseEntity<ApiResponse<List<MasterScheduleDto>>> =
        ResponseEntity.ok(ApiResponse.success(masterScheduleCommandService.replaceSchedule(user, dto)))

    @PostMapping("/api/v1/app/masters/me/portfolio")
    @PreAuthorize("hasRole('MASTER')")
    fun addPortfolioPhoto(
        @AuthenticationPrincipal user: User,
        @Valid @RequestBody dto: AddPortfolioPhotoDto,
    ): ResponseEntity<ApiResponse<PortfolioPhotoDto>> =
        ResponseEntity.status(HttpStatus.CREATED)
            .body(ApiResponse.success(masterPortfolioService.addPortfolioPhoto(user, dto)))

    @PutMapping("/api/v1/app/masters/me/portfolio/{photoId}")
    @PreAuthorize("hasRole('MASTER')")
    fun updatePortfolioPhoto(
        @AuthenticationPrincipal user: User,
        @PathVariable photoId: UUID,
        @RequestBody dto: UpdatePortfolioPhotoDto,
    ): ResponseEntity<ApiResponse<PortfolioPhotoDto>> =
        ResponseEntity.ok(ApiResponse.success(masterPortfolioService.updatePortfolioPhoto(user, photoId, dto)))

    @PutMapping("/api/v1/app/masters/me/portfolio/reorder")
    @PreAuthorize("hasRole('MASTER')")
    fun reorderPortfolio(
        @AuthenticationPrincipal user: User,
        @Valid @RequestBody dto: com.qleex.masters.dto.ReorderPortfolioDto,
    ): ResponseEntity<ApiResponse<List<PortfolioPhotoDto>>> =
        ResponseEntity.ok(ApiResponse.success(masterPortfolioService.reorderPortfolio(user, dto)))

    @DeleteMapping("/api/v1/app/masters/me/portfolio/{photoId}")
    @PreAuthorize("hasRole('MASTER')")
    fun deletePortfolioPhoto(
        @AuthenticationPrincipal user: User,
        @PathVariable photoId: UUID,
    ): ResponseEntity<ApiResponse<Unit>> {
        masterPortfolioService.deletePortfolioPhoto(user, photoId)
        return ResponseEntity.ok(ApiResponse.success(Unit))
    }

    @GetMapping("/api/v1/public/masters/{masterId}/portfolio")
    fun getPortfolio(
        @PathVariable masterId: UUID,
        @RequestParam(required = false) serviceId: UUID?,
    ): ResponseEntity<ApiResponse<List<PortfolioPhotoDto>>> =
        ResponseEntity.ok(ApiResponse.success(masterPortfolioService.getPortfolioForMaster(masterId, serviceId)))

    // ── Profile Lifecycle ────────────────────────────────────────────────────────

    @PutMapping("/api/v1/app/masters/me/deactivate")
    @PreAuthorize("hasRole('MASTER')")
    fun deactivateProfile(@AuthenticationPrincipal user: User): ResponseEntity<ApiResponse<MasterProfileDto>> =
        ResponseEntity.ok(ApiResponse.success(masterProfileLifecycleService.deactivate(user)))

    @PutMapping("/api/v1/app/masters/me/activate")
    @PreAuthorize("hasRole('MASTER')")
    fun activateProfile(@AuthenticationPrincipal user: User): ResponseEntity<ApiResponse<MasterProfileDto>> =
        ResponseEntity.ok(ApiResponse.success(masterProfileLifecycleService.activate(user)))

    @DeleteMapping("/api/v1/app/masters/me")
    @PreAuthorize("hasRole('MASTER')")
    fun requestProfileDeletion(@AuthenticationPrincipal user: User): ResponseEntity<ApiResponse<MasterProfileDto>> =
        ResponseEntity.ok(ApiResponse.success(masterProfileLifecycleService.requestDeletion(user)))

    @PostMapping("/api/v1/app/masters/me/restore")
    @PreAuthorize("hasRole('MASTER')")
    fun restoreProfile(@AuthenticationPrincipal user: User): ResponseEntity<ApiResponse<MasterProfileDto>> =
        ResponseEntity.ok(ApiResponse.success(masterProfileLifecycleService.restore(user)))

    // ── Schedule Exceptions ─────────────────────────────────────────────────────

    @GetMapping("/api/v1/app/masters/me/schedule-exceptions")
    @PreAuthorize("hasRole('MASTER')")
    fun getScheduleExceptions(
        @AuthenticationPrincipal user: User,
    ): ResponseEntity<ApiResponse<List<ScheduleExceptionDto>>> =
        ResponseEntity.ok(ApiResponse.success(masterScheduleCommandService.getScheduleExceptions(user)))

    @PostMapping("/api/v1/app/masters/me/schedule-exceptions")
    @PreAuthorize("hasRole('MASTER')")
    fun upsertScheduleException(
        @AuthenticationPrincipal user: User,
        @Valid @RequestBody dto: CreateScheduleExceptionDto,
    ): ResponseEntity<ApiResponse<ScheduleExceptionDto>> =
        ResponseEntity.ok(ApiResponse.success(masterScheduleCommandService.upsertScheduleException(user, dto)))

    @DeleteMapping("/api/v1/app/masters/me/schedule-exceptions/{exceptionId}")
    @PreAuthorize("hasRole('MASTER')")
    fun deleteScheduleException(
        @AuthenticationPrincipal user: User,
        @PathVariable exceptionId: UUID,
    ): ResponseEntity<ApiResponse<Unit>> {
        masterScheduleCommandService.deleteScheduleException(user, exceptionId)
        return ResponseEntity.ok(ApiResponse.success(Unit))
    }

    // ── Vacation ──────────────────────────────────────────────────────────────────

    @PutMapping("/api/v1/app/masters/me/vacation")
    @PreAuthorize("hasRole('MASTER')")
    fun setVacation(
        @AuthenticationPrincipal user: User,
        @Valid @RequestBody dto: SetVacationDto,
    ): ResponseEntity<ApiResponse<SetVacationResultDto>> =
        ResponseEntity.ok(ApiResponse.success(masterScheduleCommandService.setVacation(user, dto)))

    // ── Slug management ─────────────────────────────────────────────────────────

    @PutMapping("/api/v1/app/masters/me/slug")
    @PreAuthorize("hasRole('MASTER')")
    fun updateSlug(
        @AuthenticationPrincipal user: User,
        @Valid @RequestBody dto: UpdateSlugDto,
    ): ResponseEntity<ApiResponse<MasterProfileDto>> =
        ResponseEntity.ok(ApiResponse.success(masterProfileService.updateSlug(user, dto.slug)))

    @GetMapping("/api/v1/app/masters/me/slug/check")
    @PreAuthorize("hasRole('MASTER')")
    fun checkSlug(
        @AuthenticationPrincipal user: User,
        @RequestParam slug: String,
    ): ResponseEntity<ApiResponse<SlugCheckDto>> {
        val master = masterProfileService.getMasterProfileByUser(user)
        return ResponseEntity.ok(ApiResponse.success(masterProfileService.checkSlugAvailability(slug, master.id!!)))
    }

    @GetMapping("/api/v1/app/masters/{masterId}/viewer-context")
    fun getViewerContext(
        @AuthenticationPrincipal user: User,
        @PathVariable masterId: UUID,
    ): ResponseEntity<ApiResponse<ViewerContextDto>> =
        ResponseEntity.ok(ApiResponse.success(favoriteService.getViewerContext(user, masterId)))
}
