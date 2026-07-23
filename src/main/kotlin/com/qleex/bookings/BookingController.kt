package com.qleex.bookings

import com.qleex.bookings.dto.AssignSalonMasterDto
import com.qleex.bookings.dto.BookingDto
import com.qleex.bookings.dto.CancelBookingDto
import com.qleex.bookings.dto.CreateBookingDto
import com.qleex.bookings.dto.MoveBookingDto
import com.qleex.bookings.dto.RescheduleBookingDto
import com.qleex.bookings.dto.RescheduleResultDto
import com.qleex.bookings.dto.SlotDto
import com.qleex.bookings.dto.WalkInBookingDto
import com.qleex.bookings.enums.BookingStatus
import com.qleex.bookings.repository.BookingRepository
import com.qleex.clientnotes.dto.UpdateBookingNoteDto
import com.qleex.common.exception.BusinessRuleException
import com.qleex.common.exception.NotFoundException
import com.qleex.common.response.ApiResponse
import com.qleex.common.response.PaginationDefaults
import com.qleex.payments.dto.CreateTipDto
import com.qleex.payments.dto.TipResultDto
import com.qleex.security.ClientIpResolver
import com.qleex.users.entity.User
import jakarta.servlet.http.HttpServletRequest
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
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID

@RestController
@RequestMapping("/api/v1/app/bookings")
class BookingController(
    private val bookingService: BookingService,
    private val bookingLifecycleCommandService: BookingLifecycleCommandService,
    private val rescheduleCommandService: RescheduleCommandService,
    private val bookingMoveService: BookingMoveService,
    private val walkInBookingService: WalkInBookingService,
    private val bookingQueryService: BookingQueryService,
    private val tipCommandService: TipCommandService,
    private val iCalService: ICalService,
    private val bookingRepository: BookingRepository,
    private val rescheduleSuggestionService: RescheduleSuggestionService,
    private val salonBookingService: com.qleex.salons.SalonBookingService,
    private val clientIpResolver: ClientIpResolver,
) {
    @PostMapping
    fun createBooking(
        @AuthenticationPrincipal user: User,
        @Valid @RequestBody dto: CreateBookingDto,
        request: HttpServletRequest,
    ): ResponseEntity<ApiResponse<BookingDto>> =
        ResponseEntity.status(HttpStatus.CREATED)
            .body(ApiResponse.success(bookingService.createBooking(user, dto, clientIp = clientIpResolver.resolve(request), userAgent = request.getHeader("User-Agent"))))

    /** MASTER logs a walk-in client (physically present). In-place, no @Future, find-or-create
     *  the client by phone; keeps slot-overlap validation. */
    @PreAuthorize("hasRole('MASTER')")
    @PostMapping("/walk-in")
    fun createWalkIn(
        @AuthenticationPrincipal user: User,
        @Valid @RequestBody dto: WalkInBookingDto,
    ): ResponseEntity<ApiResponse<BookingDto>> =
        ResponseEntity.status(HttpStatus.CREATED)
            .body(ApiResponse.success(walkInBookingService.createWalkIn(user, dto)))

    @GetMapping
    fun getMyBookings(
        @AuthenticationPrincipal user: User,
        @RequestParam(defaultValue = "false") paginated: Boolean,
        @RequestParam(defaultValue = "0") page: Int,
        @RequestParam(defaultValue = "50") size: Int,
        @RequestParam(required = false) status: BookingStatus?,
        @RequestParam(required = false) from: Instant?,
        @RequestParam(required = false) to: Instant?,
    ): ResponseEntity<ApiResponse<*>> {
        // Validate date-range params: both or neither, from < to, max 90 days
        if ((from == null) != (to == null)) {
            throw BusinessRuleException("Параметры from и to должны быть указаны вместе")
        }
        if (from != null && to != null) {
            if (!from.isBefore(to)) {
                throw BusinessRuleException("Параметр from должен быть раньше to")
            }
            if (ChronoUnit.DAYS.between(from, to) > 90) {
                throw BusinessRuleException("Максимальный диапазон — 90 дней")
            }
        }
        if (!paginated) {
            return ResponseEntity.ok(ApiResponse.success(bookingQueryService.getMyBookings(user, status, from, to)))
        }
        val clampedSize = size.coerceIn(1, PaginationDefaults.MAX_PAGE_SIZE)
        val clampedPage = page.coerceAtLeast(0)
        return ResponseEntity.ok(ApiResponse.success(bookingQueryService.getMyBookingsPaged(user, clampedPage, clampedSize, status)))
    }

    @GetMapping("/{bookingId}")
    fun getBooking(
        @AuthenticationPrincipal user: User,
        @PathVariable bookingId: UUID,
    ): ResponseEntity<ApiResponse<BookingDto>> =
        ResponseEntity.ok(ApiResponse.success(bookingQueryService.getBooking(user, bookingId)))

    @DeleteMapping("/{bookingId}")
    fun cancelBookingAsClient(
        @AuthenticationPrincipal user: User,
        @PathVariable bookingId: UUID,
        @RequestBody(required = false) dto: CancelBookingDto?,
    ): ResponseEntity<ApiResponse<BookingDto>> =
        ResponseEntity.ok(ApiResponse.success(bookingLifecycleCommandService.cancelBooking(user, bookingId, dto ?: CancelBookingDto())))

    @PostMapping("/{bookingId}/confirm")
    @PreAuthorize("hasRole('MASTER')")
    fun confirmBooking(
        @AuthenticationPrincipal user: User,
        @PathVariable bookingId: UUID,
    ): ResponseEntity<ApiResponse<BookingDto>> =
        ResponseEntity.ok(ApiResponse.success(bookingLifecycleCommandService.confirmBooking(user, bookingId)))

    @PostMapping("/{bookingId}/cancel")
    @PreAuthorize("hasRole('MASTER')")
    fun cancelBookingAsMaster(
        @AuthenticationPrincipal user: User,
        @PathVariable bookingId: UUID,
        @RequestBody(required = false) dto: CancelBookingDto?,
    ): ResponseEntity<ApiResponse<BookingDto>> =
        ResponseEntity.ok(ApiResponse.success(bookingLifecycleCommandService.cancelBooking(user, bookingId, dto ?: CancelBookingDto())))

    @PostMapping("/{bookingId}/complete")
    @PreAuthorize("hasRole('MASTER')")
    fun completeBooking(
        @AuthenticationPrincipal user: User,
        @PathVariable bookingId: UUID,
    ): ResponseEntity<ApiResponse<BookingDto>> =
        ResponseEntity.ok(ApiResponse.success(bookingLifecycleCommandService.completeBooking(user, bookingId)))

    @PostMapping("/{bookingId}/arrive")
    @PreAuthorize("hasRole('MASTER')")
    fun markClientArrived(
        @AuthenticationPrincipal user: User,
        @PathVariable bookingId: UUID,
    ): ResponseEntity<ApiResponse<BookingDto>> =
        ResponseEntity.ok(ApiResponse.success(bookingLifecycleCommandService.markClientArrived(user, bookingId)))

    @PostMapping("/{bookingId}/no-show")
    @PreAuthorize("hasRole('MASTER')")
    fun markNoShow(
        @AuthenticationPrincipal user: User,
        @PathVariable bookingId: UUID,
    ): ResponseEntity<ApiResponse<BookingDto>> =
        ResponseEntity.ok(ApiResponse.success(bookingLifecycleCommandService.markNoShow(user, bookingId)))

    @PostMapping("/{bookingId}/reschedule")
    fun rescheduleBooking(
        @AuthenticationPrincipal user: User,
        @PathVariable bookingId: UUID,
        @Valid @RequestBody dto: RescheduleBookingDto,
    ): ResponseEntity<ApiResponse<RescheduleResultDto>> =
        ResponseEntity.ok(ApiResponse.success(rescheduleCommandService.rescheduleBooking(user, bookingId, dto)))

    @PutMapping("/{bookingId}/note")
    @PreAuthorize("hasRole('MASTER')")
    fun updateBookingNote(
        @AuthenticationPrincipal user: User,
        @PathVariable bookingId: UUID,
        @Valid @RequestBody dto: UpdateBookingNoteDto,
    ): ResponseEntity<ApiResponse<BookingDto>> =
        ResponseEntity.ok(ApiResponse.success(bookingService.updateBookingNote(user, bookingId, dto)))

    @PostMapping("/{bookingId}/tip")
    fun tipMaster(
        @AuthenticationPrincipal user: User,
        @PathVariable bookingId: UUID,
        @Valid @RequestBody dto: CreateTipDto,
    ): ResponseEntity<ApiResponse<TipResultDto>> =
        ResponseEntity.ok(ApiResponse.success(tipCommandService.tipBooking(user, bookingId, dto)))

    @GetMapping("/{bookingId}/reschedule-suggestions")
    fun getRescheduleSuggestions(
        @AuthenticationPrincipal user: User,
        @PathVariable bookingId: UUID,
    ): ResponseEntity<ApiResponse<List<SlotDto>>> {
        val booking = bookingRepository.findById(bookingId)
            .orElseThrow { NotFoundException("Запись не найдена") }
        if (booking.client.id != user.id && booking.master.user.id != user.id)
            throw NotFoundException("Запись не найдена")
        if (booking.status !in listOf(BookingStatus.PENDING, BookingStatus.CONFIRMED))
            throw BusinessRuleException("Предложения доступны только для активных записей")
        return ResponseEntity.ok(ApiResponse.success(rescheduleSuggestionService.getSuggestions(booking)))
    }

    @PreAuthorize("hasRole('MASTER')")
    @PutMapping("/{bookingId}/assign-master")
    fun assignSalonMaster(
        @AuthenticationPrincipal user: User,
        @PathVariable bookingId: UUID,
        @Valid @RequestBody dto: AssignSalonMasterDto,
    ): ResponseEntity<ApiResponse<BookingDto>> =
        ResponseEntity.ok(ApiResponse.success(bookingService.assignSalonMaster(user, bookingId, dto)))

    /**
     * Assign / reassign / clear (`salonResourceId = null`) the salon resource (room/equipment)
     * a booking occupies (V87). Sibling of assign-master; owner-only, both booking and resource
     * must belong to the caller's salon; 409 «Ресурс занят в это время» on an overlap.
     */
    @PreAuthorize("hasRole('MASTER')")
    @PutMapping("/{bookingId}/resource")
    fun setBookingResource(
        @AuthenticationPrincipal user: User,
        @PathVariable bookingId: UUID,
        @RequestBody dto: com.qleex.salons.dto.SetBookingResourceDto,
    ): ResponseEntity<ApiResponse<BookingDto>> =
        ResponseEntity.ok(ApiResponse.success(salonBookingService.setBookingResource(user, bookingId, dto.salonResourceId)))

    /**
     * MASTER in-place move (drag-to-reschedule). In-place time mutation — not the
     * client cancel+recreate reschedule. Idempotent on `moveId`; `validateOnly=true`
     * is a dry-run for the live overlap-ghost (returns 200/4xx without mutating).
     */
    @PreAuthorize("hasRole('MASTER')")
    @PostMapping("/{bookingId}/move")
    fun moveBooking(
        @AuthenticationPrincipal user: User,
        @PathVariable bookingId: UUID,
        @Valid @RequestBody dto: MoveBookingDto,
    ): ResponseEntity<ApiResponse<BookingDto>> =
        ResponseEntity.ok(ApiResponse.success(bookingMoveService.moveBooking(user, bookingId, dto)))

    @GetMapping("/{bookingId}/calendar", produces = ["text/calendar"])
    fun getBookingCalendar(
        @AuthenticationPrincipal user: User,
        @PathVariable bookingId: UUID,
    ): ResponseEntity<ByteArray> {
        val booking = bookingService.getBookingEntity(user, bookingId)
        val ics = iCalService.generateIcs(booking)
        val filename = "booking-${BookingNumberFormatter.format(booking.bookingNumber)}.ics"
        return ResponseEntity.ok()
            .header("Content-Type", "text/calendar; charset=UTF-8")
            .header("Content-Disposition", "attachment; filename=\"$filename\"")
            .header("Cache-Control", "no-store, private")
            .body(ics)
    }
}
