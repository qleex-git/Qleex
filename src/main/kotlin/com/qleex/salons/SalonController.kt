package com.qleex.salons

import com.qleex.analytics.AnalyticsPeriod
import com.qleex.analytics.QueryGuardrailProperties
import com.qleex.bookings.SlotAvailabilityService
import com.qleex.bookings.dto.BookingDto
import com.qleex.bookings.dto.SlotDto
import com.qleex.bookings.enums.BookingStatus
import com.qleex.clientnotes.dto.BirthdayDto
import com.qleex.clientnotes.dto.ClientVisitDto
import com.qleex.clientnotes.dto.MasterClientDto
import com.qleex.clientnotes.enums.ClientSegment
import com.qleex.clientnotes.enums.ClientSort
import com.qleex.common.exception.NotFoundException
import com.qleex.common.response.ApiResponse
import com.qleex.masters.dto.CreateScheduleExceptionDto
import com.qleex.masters.dto.CreateTimeBlockDto
import com.qleex.masters.dto.ScheduleExceptionDto
import com.qleex.masters.dto.SetVacationDto
import com.qleex.masters.dto.TimeBlockDto
import com.qleex.salons.dto.AssignSalonServiceDto
import com.qleex.salons.dto.CreateSalonDto
import com.qleex.salons.dto.CreateSalonMasterDto
import com.qleex.salons.dto.CreateSalonServiceDto
import com.qleex.salons.dto.SalonAnySlotDto
import com.qleex.salons.dto.SalonCalendarDto
import com.qleex.salons.dto.SalonCatalogServiceDto
import com.qleex.salons.dto.SalonClientMixDto
import com.qleex.salons.dto.SalonDashboardDto
import com.qleex.salons.dto.SalonDto
import com.qleex.salons.dto.SalonListingDto
import com.qleex.salons.dto.SalonMasterDetailStatsDto
import com.qleex.salons.dto.SalonMasterDto
import com.qleex.salons.dto.SalonMasterScheduleDto
import com.qleex.salons.dto.SalonMasterServiceDto
import com.qleex.salons.dto.SalonOccupancyDto
import com.qleex.salons.dto.SalonPeakTimesDto
import com.qleex.salons.dto.SalonSearchResultDto
import com.qleex.salons.dto.SalonServiceBreakdownDto
import com.qleex.salons.dto.SalonServiceDto
import com.qleex.salons.dto.SalonServiceOfferingDto
import com.qleex.salons.dto.SetBufferDto
import com.qleex.salons.dto.SetSalonMasterSlotStepDto
import com.qleex.salons.dto.SetSalonMasterVacationResultDto
import com.qleex.salons.dto.SlotSortMode
import com.qleex.salons.dto.UpdateSalonDto
import com.qleex.salons.dto.UpdateSalonMasterDto
import com.qleex.salons.dto.UpdateSalonServiceDto
import com.qleex.users.entity.User
import jakarta.validation.Valid
import org.springframework.data.domain.Page
import org.springframework.format.annotation.DateTimeFormat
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
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

@RestController
class SalonController(
    private val salonService: SalonService,
    private val salonMasterService: SalonMasterService,
    private val salonCalendarQueryService: SalonCalendarQueryService,
    private val slotAvailabilityService: SlotAvailabilityService,
    private val salonAnalyticsQueries: SalonAnalyticsQueries,
    private val salonMasterScheduleService: SalonMasterScheduleService,
    private val salonClientService: SalonClientService,
    private val salonClientExportService: SalonClientExportService,
    private val salonCatalogService: SalonCatalogService,
    private val salonServiceCatalogService: SalonServiceCatalogService,
    private val crossMasterRecoveryService: CrossMasterRecoveryService,
    private val teamChatService: com.qleex.salons.teamchat.TeamChatService,
    private val salonLifecycleService: SalonLifecycleService,
    private val salonBookingService: SalonBookingService,
    private val salonCatalogSearchService: SalonCatalogSearchService,
    private val salonResourceService: SalonResourceService,
    private val guardrails: QueryGuardrailProperties,
) {
    // ── Public ───────────────────────────────────────────────────────────────────

    @GetMapping("/api/v1/public/salons")
    fun listPublicSalons(
        @RequestParam(required = false) city: String?,
        @RequestParam(required = false) q: String?,
        @RequestParam(defaultValue = "0") page: Int,
        @RequestParam(defaultValue = "20") size: Int,
    ): ResponseEntity<ApiResponse<List<SalonListingDto>>> =
        ResponseEntity.ok(ApiResponse.success(salonService.listPublicSalons(city, q, page, size)))

    /**
     * Spatial salon search for the catalog map.
     *
     * `?bbox=minLat,minLng,maxLat,maxLng` — viewport filter via `ST_Intersects`.
     * `?lat=&lng=&radiusKm=` — radius filter via `ST_DWithin`.
     * `?sort=DISTANCE|RATING|POPULAR|NEWEST|DEFAULT`.
     *
     * Results are capped at 500 with `truncated=true` when the total
     * exceeds the returned page, so the frontend can prompt "zoom in"
     * instead of silently clipping.
     */
    @GetMapping("/api/v1/public/salons/search")
    fun searchSalons(
        @RequestParam(required = false) query: String?,
        @RequestParam(required = false) city: String?,
        @RequestParam(required = false, defaultValue = "DEFAULT") sort: String,
        @RequestParam(required = false) latitude: Double?,
        @RequestParam(required = false) longitude: Double?,
        @RequestParam(required = false) radiusKm: Int?,
        @RequestParam(required = false) bbox: String?,
        @RequestParam(required = false) minRating: Double?,
        @RequestParam(defaultValue = "200") limit: Int,
        @RequestParam(defaultValue = "0") offset: Int,
    ): ResponseEntity<ApiResponse<SalonSearchResultDto>> =
        ResponseEntity.ok(
            ApiResponse.success(
                salonCatalogSearchService.search(
                    query = query,
                    city = city,
                    sort = sort,
                    lat = latitude,
                    lng = longitude,
                    radiusKm = radiusKm,
                    bbox = com.qleex.masters.dto.BoundingBox.parse(bbox),
                    minRating = minRating,
                    limit = limit,
                    offset = offset,
                ),
            ),
        )

    @GetMapping("/api/v1/public/salons/{salonId}")
    fun getSalon(@PathVariable salonId: UUID): ResponseEntity<ApiResponse<SalonDto>> =
        ResponseEntity.ok(ApiResponse.success(salonService.getSalon(salonId)))

    // ── Owner management ─────────────────────────────────────────────────────────

    @GetMapping("/api/v1/app/salons/me")
    @PreAuthorize("hasRole('MASTER')")
    fun getMySalon(
        @AuthenticationPrincipal user: User,
    ): ResponseEntity<ApiResponse<SalonDto>> =
        ResponseEntity.ok(ApiResponse.success(salonService.getMySalon(user)))

    @PostMapping("/api/v1/app/salons")
    @PreAuthorize("hasRole('MASTER')")
    fun createSalon(
        @AuthenticationPrincipal user: User,
        @Valid @RequestBody dto: CreateSalonDto,
    ): ResponseEntity<ApiResponse<SalonDto>> =
        ResponseEntity.status(HttpStatus.CREATED)
            .body(ApiResponse.success(salonService.createSalon(user, dto)))

    @PutMapping("/api/v1/app/salons/me")
    @PreAuthorize("hasRole('MASTER')")
    fun updateSalon(
        @AuthenticationPrincipal user: User,
        @Valid @RequestBody dto: UpdateSalonDto,
    ): ResponseEntity<ApiResponse<SalonDto>> =
        ResponseEntity.ok(ApiResponse.success(salonService.updateSalon(user, dto)))

    @PostMapping("/api/v1/app/salons/me/masters/{userId}")
    @PreAuthorize("hasRole('MASTER')")
    fun inviteMaster(
        @AuthenticationPrincipal user: User,
        @PathVariable userId: UUID,
    ): ResponseEntity<ApiResponse<Unit>> {
        salonService.inviteMaster(user, userId)
        return ResponseEntity.ok(ApiResponse.success(Unit))
    }

    @DeleteMapping("/api/v1/app/salons/me/masters/{userId}")
    @PreAuthorize("hasRole('MASTER')")
    fun removeMaster(
        @AuthenticationPrincipal user: User,
        @PathVariable userId: UUID,
    ): ResponseEntity<ApiResponse<Unit>> {
        salonService.removeMaster(user, userId)
        return ResponseEntity.ok(ApiResponse.success(Unit))
    }

    // ── Salon Lifecycle ────────────────────────────────────────────────────────

    @PutMapping("/api/v1/app/salons/me/deactivate")
    @PreAuthorize("hasRole('MASTER')")
    fun deactivateSalon(@AuthenticationPrincipal user: User): ResponseEntity<ApiResponse<SalonDto>> =
        ResponseEntity.ok(ApiResponse.success(salonLifecycleService.deactivate(user)))

    @PutMapping("/api/v1/app/salons/me/activate")
    @PreAuthorize("hasRole('MASTER')")
    fun activateSalon(@AuthenticationPrincipal user: User): ResponseEntity<ApiResponse<SalonDto>> =
        ResponseEntity.ok(ApiResponse.success(salonLifecycleService.activate(user)))

    @DeleteMapping("/api/v1/app/salons/me")
    @PreAuthorize("hasRole('MASTER')")
    fun requestSalonDeletion(@AuthenticationPrincipal user: User): ResponseEntity<ApiResponse<SalonDto>> =
        ResponseEntity.ok(ApiResponse.success(salonLifecycleService.requestDeletion(user)))

    @PostMapping("/api/v1/app/salons/me/restore")
    @PreAuthorize("hasRole('MASTER')")
    fun restoreSalon(@AuthenticationPrincipal user: User): ResponseEntity<ApiResponse<SalonDto>> =
        ResponseEntity.ok(ApiResponse.success(salonLifecycleService.restore(user)))

    // ── Salon Analytics ─────────────────────────────────────────────────────────

    @GetMapping("/api/v1/app/salons/me/stats")
    @PreAuthorize("hasRole('MASTER')")
    fun getSalonStats(
        @AuthenticationPrincipal user: User,
        @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) from: LocalDate?,
        @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) to: LocalDate?,
    ): ResponseEntity<ApiResponse<SalonDashboardDto>> {
        val salon = salonService.getMySalon(user)
        val masters = salonMasterService.listMasters(salon.id)
        val masterIds = masters.map { it.id }
        val period = salonPeriod(from, to)
        val dashboard = salonAnalyticsQueries.getDashboard(masterIds, masters.size, period)
        return ResponseEntity.ok(ApiResponse.success(dashboard))
    }

    private fun salonPeriod(from: LocalDate?, to: LocalDate?): AnalyticsPeriod {
        if ((from == null) != (to == null)) {
            throw IllegalArgumentException("Both 'from' and 'to' must be provided, or both omitted")
        }
        return (if (from != null && to != null) AnalyticsPeriod(from, to)
        else AnalyticsPeriod.lastNDays(guardrails.defaultRangeDays.toLong()))
            .validated(guardrails)
    }

    @GetMapping("/api/v1/app/salons/me/salon-masters/{id}/stats")
    @PreAuthorize("hasRole('MASTER')")
    fun getSalonMasterStats(
        @AuthenticationPrincipal user: User,
        @PathVariable id: UUID,
        @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) from: LocalDate?,
        @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) to: LocalDate?,
    ): ResponseEntity<ApiResponse<SalonMasterDetailStatsDto>> {
        val salon = salonService.getMySalon(user)
        val masters = salonMasterService.listMasters(salon.id)
        val master = masters.find { it.id == id }
            ?: throw NotFoundException("Мастер салона не найден")
        val period = salonPeriod(from, to)
        val stats = salonAnalyticsQueries.getMasterDetail(id, master.displayName, period)
        return ResponseEntity.ok(ApiResponse.success(stats))
    }

    @GetMapping("/api/v1/app/salons/me/analytics/services")
    @PreAuthorize("hasRole('MASTER')")
    fun getSalonServiceBreakdown(
        @AuthenticationPrincipal user: User,
        @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) from: LocalDate?,
        @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) to: LocalDate?,
    ): ResponseEntity<ApiResponse<SalonServiceBreakdownDto>> {
        val (masterIds, ownerTz) = resolveSalonContext(user)
        val period = salonPeriod(from, to)
        return ResponseEntity.ok(ApiResponse.success(salonAnalyticsQueries.getServiceBreakdown(masterIds, ownerTz, period)))
    }

    @GetMapping("/api/v1/app/salons/me/analytics/peak-times")
    @PreAuthorize("hasRole('MASTER')")
    fun getSalonPeakTimes(
        @AuthenticationPrincipal user: User,
        @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) from: LocalDate?,
        @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) to: LocalDate?,
    ): ResponseEntity<ApiResponse<SalonPeakTimesDto>> {
        val (masterIds, ownerTz) = resolveSalonContext(user)
        val period = salonPeriod(from, to)
        return ResponseEntity.ok(ApiResponse.success(salonAnalyticsQueries.getPeakTimes(masterIds, ownerTz, period)))
    }

    @GetMapping("/api/v1/app/salons/me/analytics/client-mix")
    @PreAuthorize("hasRole('MASTER')")
    fun getSalonClientMix(
        @AuthenticationPrincipal user: User,
        @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) from: LocalDate?,
        @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) to: LocalDate?,
    ): ResponseEntity<ApiResponse<SalonClientMixDto>> {
        val (masterIds, _) = resolveSalonContext(user)
        val period = salonPeriod(from, to)
        return ResponseEntity.ok(ApiResponse.success(salonAnalyticsQueries.getClientMix(masterIds, period)))
    }

    // ── Ресурсы (кабинеты/оборудование) ────────────────────────────────────────
    @GetMapping("/api/v1/app/salons/me/resources")
    @PreAuthorize("hasRole('MASTER')")
    fun listResources(
        @AuthenticationPrincipal user: User,
    ): ResponseEntity<ApiResponse<List<com.qleex.salons.dto.SalonResourceDto>>> =
        ResponseEntity.ok(ApiResponse.success(salonResourceService.listResources(user)))

    @PostMapping("/api/v1/app/salons/me/resources")
    @PreAuthorize("hasRole('MASTER')")
    fun createResource(
        @AuthenticationPrincipal user: User,
        @RequestBody @jakarta.validation.Valid dto: com.qleex.salons.dto.CreateSalonResourceDto,
    ): ResponseEntity<ApiResponse<com.qleex.salons.dto.SalonResourceDto>> =
        ResponseEntity.status(org.springframework.http.HttpStatus.CREATED)
            .body(ApiResponse.success(salonResourceService.createResource(user, dto)))

    @PutMapping("/api/v1/app/salons/me/resources/{id}")
    @PreAuthorize("hasRole('MASTER')")
    fun updateResource(
        @AuthenticationPrincipal user: User,
        @PathVariable id: UUID,
        @RequestBody @jakarta.validation.Valid dto: com.qleex.salons.dto.UpdateSalonResourceDto,
    ): ResponseEntity<ApiResponse<com.qleex.salons.dto.SalonResourceDto>> =
        ResponseEntity.ok(ApiResponse.success(salonResourceService.updateResource(user, id, dto)))

    @DeleteMapping("/api/v1/app/salons/me/resources/{id}")
    @PreAuthorize("hasRole('MASTER')")
    fun deleteResource(
        @AuthenticationPrincipal user: User,
        @PathVariable id: UUID,
    ): ResponseEntity<ApiResponse<Unit>> {
        salonResourceService.deactivateResource(user, id)
        return ResponseEntity.ok(ApiResponse.success(Unit))
    }

    /** Assign / reassign / clear the resource a salon booking occupies (journal action). */
    @PutMapping("/api/v1/app/salons/me/bookings/{id}/resource")
    @PreAuthorize("hasRole('MASTER')")
    fun setBookingResource(
        @AuthenticationPrincipal user: User,
        @PathVariable id: UUID,
        @RequestBody dto: com.qleex.salons.dto.SetBookingResourceDto,
    ): ResponseEntity<ApiResponse<com.qleex.bookings.dto.BookingDto>> =
        ResponseEntity.ok(ApiResponse.success(salonBookingService.setBookingResource(user, id, dto.salonResourceId)))

    @GetMapping("/api/v1/app/salons/me/analytics/occupancy")
    @PreAuthorize("hasRole('MASTER')")
    fun getSalonOccupancy(
        @AuthenticationPrincipal user: User,
        @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) from: LocalDate?,
        @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) to: LocalDate?,
    ): ResponseEntity<ApiResponse<SalonOccupancyDto>> {
        val (masterIds, _) = resolveSalonContext(user)
        val period = salonPeriod(from, to)
        return ResponseEntity.ok(ApiResponse.success(salonAnalyticsQueries.getOccupancy(masterIds, period)))
    }

    private fun resolveSalonContext(user: User): Pair<List<UUID>, String> {
        val salon = salonService.getMySalon(user)
        val masters = salonMasterService.listMasters(salon.id)
        val masterIds = masters.map { it.id }
        val ownerTz = salonService.resolveOwnerTimezone(user)
        return masterIds to ownerTz
    }

    // ── Salon CRM ─────────────────────────────────────────────────────────────────

    @GetMapping("/api/v1/app/salons/me/clients")
    @PreAuthorize("hasRole('MASTER')")
    fun getSalonClients(
        @AuthenticationPrincipal user: User,
        @RequestParam(required = false) salonMasterId: UUID?,
        @RequestParam(required = false) tagId: UUID?,
        @RequestParam(required = false) q: String?,
        @RequestParam(required = false) segment: ClientSegment?,
        @RequestParam(defaultValue = "LAST_VISIT_DESC") sort: ClientSort,
        @RequestParam(defaultValue = "0") page: Int,
        @RequestParam(defaultValue = "20") size: Int,
    ): ResponseEntity<ApiResponse<Page<MasterClientDto>>> =
        ResponseEntity.ok(ApiResponse.success(salonClientService.getClientList(user, salonMasterId, tagId, q, segment, sort, page, size)))

    @GetMapping("/api/v1/app/salons/me/clients/birthdays")
    @PreAuthorize("hasRole('MASTER')")
    fun getSalonBirthdays(
        @AuthenticationPrincipal user: User,
        @RequestParam(defaultValue = "7") days: Int,
    ): ResponseEntity<ApiResponse<List<BirthdayDto>>> =
        ResponseEntity.ok(ApiResponse.success(salonClientService.getBirthdays(user, days)))

    @GetMapping("/api/v1/app/salons/me/clients/{clientId}/visits")
    @PreAuthorize("hasRole('MASTER')")
    fun getSalonClientVisits(
        @AuthenticationPrincipal user: User,
        @PathVariable clientId: UUID,
    ): ResponseEntity<ApiResponse<List<ClientVisitDto>>> =
        ResponseEntity.ok(ApiResponse.success(salonClientService.getClientVisits(user, clientId)))

    @GetMapping("/api/v1/app/salons/me/clients/export", produces = ["text/csv"])
    @PreAuthorize("hasRole('MASTER')")
    fun exportSalonClients(@AuthenticationPrincipal user: User): ResponseEntity<ByteArray> {
        val csv = salonClientExportService.export(user)
        val date = java.time.LocalDate.now()
        return ResponseEntity.ok()
            .header("Content-Type", "text/csv; charset=UTF-8")
            .header("Content-Disposition", "attachment; filename=\"salon_clients_$date.csv\"")
            .header("Cache-Control", "no-store, private")
            .body(csv)
    }

    // ── Salon Calendar ────────────────────────────────────────────────────────────

    @GetMapping("/api/v1/app/salons/me/calendar")
    @PreAuthorize("hasRole('MASTER')")
    fun getSalonCalendar(
        @AuthenticationPrincipal user: User,
        @RequestParam from: Instant,
        @RequestParam to: Instant,
        @RequestParam(required = false) status: BookingStatus?,
    ): ResponseEntity<ApiResponse<SalonCalendarDto>> =
        ResponseEntity.ok(ApiResponse.success(salonCalendarQueryService.getSalonCalendar(user, from, to, status)))

    // ── Salon Masters (virtual) ─────────────────────────────────────────────────

    @GetMapping("/api/v1/app/salons/me/salon-masters")
    @PreAuthorize("hasRole('MASTER')")
    fun listSalonMasters(
        @AuthenticationPrincipal user: User,
    ): ResponseEntity<ApiResponse<List<SalonMasterDto>>> {
        val salon = salonService.getMySalon(user)
        return ResponseEntity.ok(ApiResponse.success(salonMasterService.listMasters(salon.id)))
    }

    @PostMapping("/api/v1/app/salons/me/salon-masters")
    @PreAuthorize("hasRole('MASTER')")
    fun createSalonMaster(
        @AuthenticationPrincipal user: User,
        @Valid @RequestBody dto: CreateSalonMasterDto,
    ): ResponseEntity<ApiResponse<SalonMasterDto>> =
        ResponseEntity.status(HttpStatus.CREATED)
            .body(ApiResponse.success(salonMasterService.createMaster(user, dto)))

    @PutMapping("/api/v1/app/salons/me/salon-masters/{id}")
    @PreAuthorize("hasRole('MASTER')")
    fun updateSalonMaster(
        @AuthenticationPrincipal user: User,
        @PathVariable id: UUID,
        @Valid @RequestBody dto: UpdateSalonMasterDto,
    ): ResponseEntity<ApiResponse<SalonMasterDto>> =
        ResponseEntity.ok(ApiResponse.success(salonMasterService.updateMaster(user, id, dto)))

    @DeleteMapping("/api/v1/app/salons/me/salon-masters/{id}")
    @PreAuthorize("hasRole('MASTER')")
    fun deactivateSalonMaster(
        @AuthenticationPrincipal user: User,
        @PathVariable id: UUID,
    ): ResponseEntity<ApiResponse<Unit>> {
        salonMasterService.deactivateMaster(user, id)
        return ResponseEntity.ok(ApiResponse.success(Unit))
    }

    @PutMapping("/api/v1/app/salons/me/salon-masters/{id}/schedule")
    @PreAuthorize("hasRole('MASTER')")
    fun replaceSalonMasterSchedule(
        @AuthenticationPrincipal user: User,
        @PathVariable id: UUID,
        @Valid @RequestBody slots: List<SalonMasterScheduleDto>,
    ): ResponseEntity<ApiResponse<List<SalonMasterScheduleDto>>> =
        ResponseEntity.ok(ApiResponse.success(salonMasterService.replaceSchedule(user, id, slots)))

    @PutMapping("/api/v1/app/salons/me/salon-masters/{id}/services")
    @PreAuthorize("hasRole('MASTER')")
    fun replaceSalonMasterServices(
        @AuthenticationPrincipal user: User,
        @PathVariable id: UUID,
        @Valid @RequestBody assignments: List<AssignSalonServiceDto>,
    ): ResponseEntity<ApiResponse<List<SalonMasterServiceDto>>> =
        ResponseEntity.ok(ApiResponse.success(salonMasterService.replaceServices(user, id, assignments)))

    // ── Salon Service Catalog ──────────────────────────────────────────────────

    @GetMapping("/api/v1/app/salons/me/services")
    @PreAuthorize("hasRole('MASTER')")
    fun listSalonServices(
        @AuthenticationPrincipal user: User,
    ): ResponseEntity<ApiResponse<List<SalonServiceDto>>> =
        ResponseEntity.ok(ApiResponse.success(salonServiceCatalogService.listServices(user)))

    @PostMapping("/api/v1/app/salons/me/services")
    @PreAuthorize("hasRole('MASTER')")
    fun createSalonService(
        @AuthenticationPrincipal user: User,
        @Valid @RequestBody dto: CreateSalonServiceDto,
    ): ResponseEntity<ApiResponse<SalonServiceDto>> =
        ResponseEntity.status(HttpStatus.CREATED)
            .body(ApiResponse.success(salonServiceCatalogService.createService(user, dto)))

    @PutMapping("/api/v1/app/salons/me/services/{id}")
    @PreAuthorize("hasRole('MASTER')")
    fun updateSalonService(
        @AuthenticationPrincipal user: User,
        @PathVariable id: UUID,
        @Valid @RequestBody dto: UpdateSalonServiceDto,
    ): ResponseEntity<ApiResponse<SalonServiceDto>> =
        ResponseEntity.ok(ApiResponse.success(salonServiceCatalogService.updateService(user, id, dto)))

    @DeleteMapping("/api/v1/app/salons/me/services/{id}")
    @PreAuthorize("hasRole('MASTER')")
    fun deleteSalonService(
        @AuthenticationPrincipal user: User,
        @PathVariable id: UUID,
    ): ResponseEntity<ApiResponse<Unit>> {
        salonServiceCatalogService.deleteService(user, id)
        return ResponseEntity.ok(ApiResponse.success(Unit))
    }

    // ── Salon Master Schedule Management ────────────────────────────────────────

    @GetMapping("/api/v1/app/salons/me/salon-masters/{id}/schedule-exceptions")
    @PreAuthorize("hasRole('MASTER')")
    fun getSalonMasterExceptions(
        @AuthenticationPrincipal user: User,
        @PathVariable id: UUID,
    ): ResponseEntity<ApiResponse<List<ScheduleExceptionDto>>> =
        ResponseEntity.ok(ApiResponse.success(salonMasterScheduleService.getScheduleExceptions(user, id)))

    @PostMapping("/api/v1/app/salons/me/salon-masters/{id}/schedule-exceptions")
    @PreAuthorize("hasRole('MASTER')")
    fun upsertSalonMasterException(
        @AuthenticationPrincipal user: User,
        @PathVariable id: UUID,
        @Valid @RequestBody dto: CreateScheduleExceptionDto,
    ): ResponseEntity<ApiResponse<ScheduleExceptionDto>> =
        ResponseEntity.ok(ApiResponse.success(salonMasterScheduleService.upsertScheduleException(user, id, dto)))

    @DeleteMapping("/api/v1/app/salons/me/salon-masters/{id}/schedule-exceptions/{excId}")
    @PreAuthorize("hasRole('MASTER')")
    fun deleteSalonMasterException(
        @AuthenticationPrincipal user: User,
        @PathVariable id: UUID,
        @PathVariable excId: UUID,
    ): ResponseEntity<ApiResponse<Unit>> {
        salonMasterScheduleService.deleteScheduleException(user, id, excId)
        return ResponseEntity.ok(ApiResponse.success(Unit))
    }

    @PutMapping("/api/v1/app/salons/me/salon-masters/{id}/vacation")
    @PreAuthorize("hasRole('MASTER')")
    fun setSalonMasterVacation(
        @AuthenticationPrincipal user: User,
        @PathVariable id: UUID,
        @Valid @RequestBody dto: SetVacationDto,
    ): ResponseEntity<ApiResponse<SetSalonMasterVacationResultDto>> =
        ResponseEntity.ok(ApiResponse.success(salonMasterScheduleService.setVacation(user, id, dto)))

    @PutMapping("/api/v1/app/salons/me/salon-masters/{id}/buffer")
    @PreAuthorize("hasRole('MASTER')")
    fun setSalonMasterBuffer(
        @AuthenticationPrincipal user: User,
        @PathVariable id: UUID,
        @Valid @RequestBody dto: SetBufferDto,
    ): ResponseEntity<ApiResponse<SalonMasterDto>> =
        ResponseEntity.ok(ApiResponse.success(salonMasterScheduleService.setBuffer(user, id, dto.bufferMinutes)))

    /**
     * Targeted «сетка записи» update for one salon master: «шаг записи» (required)
     * and «тип слотов» (optional, preserve-on-omit). Salon counterpart of
     * PUT /app/masters/me/slot-step, shaped like the /buffer sibling above because
     * salon masters are always edited one setting at a time from the team page.
     */
    @PutMapping("/api/v1/app/salons/me/salon-masters/{id}/slot-step")
    @PreAuthorize("hasRole('MASTER')")
    fun setSalonMasterSlotStep(
        @AuthenticationPrincipal user: User,
        @PathVariable id: UUID,
        @Valid @RequestBody dto: SetSalonMasterSlotStepDto,
    ): ResponseEntity<ApiResponse<SalonMasterDto>> =
        ResponseEntity.ok(
            ApiResponse.success(
                salonMasterScheduleService.setSlotStep(user, id, dto.slotStepMinutes!!, dto.slotType),
            ),
        )

    @GetMapping("/api/v1/app/salons/me/salon-masters/{id}/time-blocks")
    @PreAuthorize("hasRole('MASTER')")
    fun getSalonMasterTimeBlocks(
        @AuthenticationPrincipal user: User,
        @PathVariable id: UUID,
        @RequestParam from: Instant,
        @RequestParam to: Instant,
    ): ResponseEntity<ApiResponse<List<TimeBlockDto>>> =
        ResponseEntity.ok(ApiResponse.success(salonMasterScheduleService.getTimeBlocks(user, id, from, to)))

    @PostMapping("/api/v1/app/salons/me/salon-masters/{id}/time-blocks")
    @PreAuthorize("hasRole('MASTER')")
    fun createSalonMasterTimeBlock(
        @AuthenticationPrincipal user: User,
        @PathVariable id: UUID,
        @Valid @RequestBody dto: CreateTimeBlockDto,
    ): ResponseEntity<ApiResponse<TimeBlockDto>> =
        ResponseEntity.status(HttpStatus.CREATED)
            .body(ApiResponse.success(salonMasterScheduleService.createTimeBlock(user, id, dto)))

    @DeleteMapping("/api/v1/app/salons/me/salon-masters/{id}/time-blocks/{blockId}")
    @PreAuthorize("hasRole('MASTER')")
    fun deleteSalonMasterTimeBlock(
        @AuthenticationPrincipal user: User,
        @PathVariable id: UUID,
        @PathVariable blockId: UUID,
    ): ResponseEntity<ApiResponse<Unit>> {
        salonMasterScheduleService.deleteTimeBlock(user, id, blockId)
        return ResponseEntity.ok(ApiResponse.success(Unit))
    }

    // ── Team Chat ─────────────────────────────────────────────────────────────

    @GetMapping("/api/v1/app/salons/me/team-chat")
    @PreAuthorize("hasRole('MASTER')")
    fun getTeamMessages(
        @AuthenticationPrincipal user: User,
        @RequestParam(defaultValue = "0") page: Int,
        @RequestParam(defaultValue = "50") size: Int,
    ): ResponseEntity<ApiResponse<List<com.qleex.salons.teamchat.TeamChatMessageDto>>> =
        ResponseEntity.ok(ApiResponse.success(teamChatService.getMessages(user, page, size)))

    @PostMapping("/api/v1/app/salons/me/team-chat")
    @PreAuthorize("hasRole('MASTER')")
    fun sendTeamMessage(
        @AuthenticationPrincipal user: User,
        @Valid @RequestBody dto: com.qleex.salons.teamchat.SendTeamMessageDto,
    ): ResponseEntity<ApiResponse<com.qleex.salons.teamchat.TeamChatMessageDto>> =
        ResponseEntity.status(HttpStatus.CREATED)
            .body(ApiResponse.success(teamChatService.sendMessage(user, dto)))

    @GetMapping("/api/v1/app/salons/me/team-chat/unread")
    @PreAuthorize("hasRole('MASTER')")
    fun getTeamUnreadCount(
        @AuthenticationPrincipal user: User,
    ): ResponseEntity<ApiResponse<Long>> =
        ResponseEntity.ok(ApiResponse.success(teamChatService.getUnreadCount(user)))

    @PostMapping("/api/v1/app/salons/me/team-chat/mark-read")
    @PreAuthorize("hasRole('MASTER')")
    fun markTeamChatRead(
        @AuthenticationPrincipal user: User,
    ): ResponseEntity<ApiResponse<Unit>> {
        teamChatService.markRead(user)
        return ResponseEntity.ok(ApiResponse.success(Unit))
    }

    // ── Cross-master recovery ──────────────────────────────────────────────────

    @GetMapping("/api/v1/app/bookings/{bookingId}/alternative-masters")
    @PreAuthorize("hasRole('MASTER')")
    fun getAlternativeMasters(
        @AuthenticationPrincipal user: User,
        @PathVariable bookingId: UUID,
    ): ResponseEntity<ApiResponse<CrossMasterRecoveryDto>> =
        ResponseEntity.ok(ApiResponse.success(crossMasterRecoveryService.suggestAlternatives(bookingId, user)))

    // ── Public salon masters ────────────────────────────────────────────────────

    @GetMapping("/api/v1/public/salons/{salonId}/masters")
    fun getPublicSalonMasters(
        @PathVariable salonId: UUID,
    ): ResponseEntity<ApiResponse<List<SalonMasterDto>>> =
        ResponseEntity.ok(ApiResponse.success(salonMasterService.listPublicMasters(salonId)))

    @GetMapping("/api/v1/public/salons/{salonId}/masters/{salonMasterId}/slots")
    fun getSalonMasterSlots(
        @PathVariable salonId: UUID,
        @PathVariable salonMasterId: UUID,
        @RequestParam date: LocalDate,
        @RequestParam serviceId: UUID,
    ): ResponseEntity<ApiResponse<List<SlotDto>>> {
        val masters = salonMasterService.listPublicMasters(salonId)
        if (masters.none { it.id == salonMasterId }) {
            throw NotFoundException("Мастер не найден в этом салоне")
        }
        return ResponseEntity.ok(
            ApiResponse.success(slotAvailabilityService.getAvailableSlotsForSalonMaster(salonMasterId, date, serviceId)),
        )
    }

    // ── Public salon catalog + booking ──────────────────────────────────────────

    @GetMapping("/api/v1/public/salons/{salonId}/services")
    fun getSalonServices(
        @PathVariable salonId: UUID,
    ): ResponseEntity<ApiResponse<List<SalonCatalogServiceDto>>> =
        ResponseEntity.ok(ApiResponse.success(salonCatalogService.getServiceCatalog(salonId)))

    @GetMapping("/api/v1/public/salons/{salonId}/services/{serviceId}/masters")
    fun getSalonServiceMasters(
        @PathVariable salonId: UUID,
        @PathVariable serviceId: UUID,
    ): ResponseEntity<ApiResponse<List<SalonServiceOfferingDto>>> =
        ResponseEntity.ok(ApiResponse.success(salonCatalogService.getServiceMasters(salonId, serviceId)))

    @GetMapping("/api/v1/public/salons/{salonId}/any-slots")
    fun getSalonAnySlots(
        @PathVariable salonId: UUID,
        @RequestParam date: LocalDate,
        @RequestParam serviceId: UUID,
        @RequestParam(defaultValue = "EARLIEST") sort: SlotSortMode,
    ): ResponseEntity<ApiResponse<List<SalonAnySlotDto>>> =
        ResponseEntity.ok(ApiResponse.success(salonCatalogService.getAnyMasterSlots(salonId, date, serviceId, sort)))

    // ── Salon Reviews (public) ─────────────────────────────────────────────────

    @GetMapping("/api/v1/public/salons/{salonId}/reviews")
    fun getSalonReviews(
        @PathVariable salonId: UUID,
        @RequestParam(defaultValue = "0") page: Int,
        @RequestParam(defaultValue = "20") size: Int,
    ): ResponseEntity<ApiResponse<com.qleex.salons.dto.SalonReviewsPageDto>> =
        ResponseEntity.ok(ApiResponse.success(salonService.getSalonReviews(salonId, page, size)))

    // ── Salon Booking Creation ──────────────────────────────────────────────────

    // F37: explicit role gate. Only CLIENT books for themselves; MASTER/STAFF
    // create bookings via separate admin/master flows. Without this guard any
    // authenticated user could call the endpoint, which previously meant
    // STAFF and MASTER were silently allowed.
    @PostMapping("/api/v1/app/salons/book")
    @PreAuthorize("hasRole('CLIENT')")
    fun createSalonBooking(
        @AuthenticationPrincipal user: User,
        @Valid @RequestBody dto: com.qleex.salons.dto.CreateSalonBookingDto,
    ): ResponseEntity<ApiResponse<BookingDto>> =
        ResponseEntity.status(HttpStatus.CREATED)
            .body(ApiResponse.success(salonBookingService.createSalonBooking(user, dto)))
}
