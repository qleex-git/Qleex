package com.qleex.bookings.recurring

import com.qleex.bookings.recurring.dto.MasterRecurringBookingDto
import com.qleex.bookings.recurring.dto.RecurringBookingDto
import com.qleex.common.response.ApiResponse
import com.qleex.users.entity.User
import jakarta.validation.Valid
import org.springframework.http.ResponseEntity
import org.springframework.security.access.prepost.PreAuthorize
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.web.bind.annotation.DeleteMapping
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController
import java.util.UUID

@RestController
@RequestMapping("/api/v1/app/recurring-bookings")
class RecurringBookingController(
    private val recurringBookingService: RecurringBookingService,
    private val masterRecurringBookingService: MasterRecurringBookingService,
) {

    // T1.3 — a MASTER sets up a recurring series for one of their existing clients.
    @PostMapping("/master")
    @PreAuthorize("hasRole('MASTER')")
    fun createAsMaster(
        @AuthenticationPrincipal user: User,
        @Valid @RequestBody dto: MasterRecurringBookingDto,
    ): ResponseEntity<ApiResponse<RecurringBookingDto>> =
        ResponseEntity.ok(ApiResponse.success(RecurringBookingDto.from(masterRecurringBookingService.createForClient(user, dto))))
    @GetMapping
    fun list(
        @AuthenticationPrincipal user: User,
    ): ResponseEntity<ApiResponse<List<RecurringBookingDto>>> =
        ResponseEntity.ok(ApiResponse.success(recurringBookingService.getMySeries(user)))

    // F39: defense-in-depth — annotate the intent. Service-side ownership
    // check (`recurringBookingService.cancelByClient` verifies caller is the
    // series client) remains the primary control; this just stops MASTER/STAFF
    // from reaching the client-cancel path by mistake.
    @DeleteMapping("/{id}")
    @PreAuthorize("hasRole('CLIENT')")
    fun cancelAsClient(
        @AuthenticationPrincipal user: User,
        @PathVariable id: UUID,
    ): ResponseEntity<ApiResponse<RecurringBookingDto>> =
        ResponseEntity.ok(ApiResponse.success(recurringBookingService.cancelByClient(user, id)))

    @PostMapping("/{id}/cancel")
    @PreAuthorize("hasRole('MASTER')")
    fun cancelAsMaster(
        @AuthenticationPrincipal user: User,
        @PathVariable id: UUID,
    ): ResponseEntity<ApiResponse<RecurringBookingDto>> =
        ResponseEntity.ok(ApiResponse.success(recurringBookingService.cancelByMaster(user, id)))
}
