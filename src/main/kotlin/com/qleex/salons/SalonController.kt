package com.qleex.salons

import com.qleex.analytics.AnalyticsPeriod
import com.qleex.analytics.QueryGuardrailProperties
import com.qleex.bookings.SlotAvailabilityService
import com.qleex.bookings.dto.SlotDto
import com.qleex.bookings.enums.BookingStatus
import com.qleex.common.exception.NotFoundException
import com.qleex.common.response.ApiResponse
import com.qleex.salons.dto.CreateSalonDto
import com.qleex.salons.dto.CreateSalonMasterDto
import com.qleex.salons.dto.SalonCalendarDto
import com.qleex.salons.dto.SalonDashboardDto
import com.qleex.salons.dto.SalonDto
import com.qleex.salons.dto.SalonMasterDto
import com.qleex.salons.dto.SalonMasterScheduleDto
import com.qleex.salons.dto.SalonMasterServiceDto
import com.qleex.salons.dto.UpdateSalonDto
import com.qleex.salons.dto.UpdateSalonMasterDto
import com.qleex.users.entity.User
import jakarta.validation.Valid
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
    private val guardrails: QueryGuardrailProperties,
) {
    // ── Public ───────────────────────────────────────────────────────────────────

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
        @Valid @RequestBody services: List<SalonMasterServiceDto>,
    ): ResponseEntity<ApiResponse<List<SalonMasterServiceDto>>> =
        ResponseEntity.ok(ApiResponse.success(salonMasterService.replaceServices(user, id, services)))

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
        // Validate salon master belongs to the requested salon
        val masters = salonMasterService.listPublicMasters(salonId)
        if (masters.none { it.id == salonMasterId }) {
            throw NotFoundException("Мастер не найден в этом салоне")
        }
        return ResponseEntity.ok(
            ApiResponse.success(slotAvailabilityService.getAvailableSlotsForSalonMaster(salonMasterId, date, serviceId)),
        )
    }
}
