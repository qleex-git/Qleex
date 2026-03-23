package com.qleex.bookings.recurring

import com.qleex.bookings.recurring.dto.RecurringBookingDto
import com.qleex.common.response.ApiResponse
import com.qleex.users.entity.User
import org.springframework.http.ResponseEntity
import org.springframework.security.access.prepost.PreAuthorize
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.web.bind.annotation.DeleteMapping
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController
import java.util.UUID

@RestController
@RequestMapping("/api/v1/app/recurring-bookings")
class RecurringBookingController(
    private val recurringBookingService: RecurringBookingService,
) {
    @GetMapping
    fun list(
        @AuthenticationPrincipal user: User,
    ): ResponseEntity<ApiResponse<List<RecurringBookingDto>>> =
        ResponseEntity.ok(ApiResponse.success(recurringBookingService.getMySeries(user)))

    @DeleteMapping("/{id}")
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
