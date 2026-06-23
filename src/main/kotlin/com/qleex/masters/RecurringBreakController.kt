package com.qleex.masters

import com.qleex.common.response.ApiResponse
import com.qleex.masters.dto.CreateRecurringBreakDto
import com.qleex.masters.dto.RecurringBreakDto
import com.qleex.users.entity.User
import jakarta.validation.Valid
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.http.HttpStatus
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

/**
 * T1.5 recurring breaks. @ConditionalOnProperty → the whole controller (so all endpoints) 404s when
 * app.scheduling.recurring-breaks.enabled is false (default), matching the inventory / calendar-sync
 * dark-launch pattern. The slice-expansion the slot engine uses is gated separately inside the service.
 */
@RestController
@RequestMapping("/api/v1/app/masters/me/recurring-breaks")
@PreAuthorize("hasRole('MASTER')")
@ConditionalOnProperty(name = ["app.scheduling.recurring-breaks.enabled"], havingValue = "true")
class RecurringBreakController(private val recurringBreakService: RecurringBreakService) {

    @PostMapping
    fun create(
        @AuthenticationPrincipal user: User,
        @Valid @RequestBody dto: CreateRecurringBreakDto,
    ): ResponseEntity<ApiResponse<List<RecurringBreakDto>>> =
        ResponseEntity.status(HttpStatus.CREATED).body(ApiResponse.success(recurringBreakService.create(user, dto)))

    @GetMapping
    fun list(
        @AuthenticationPrincipal user: User,
    ): ResponseEntity<ApiResponse<List<RecurringBreakDto>>> =
        ResponseEntity.ok(ApiResponse.success(recurringBreakService.list(user)))

    @DeleteMapping("/{id}")
    fun delete(
        @AuthenticationPrincipal user: User,
        @PathVariable id: UUID,
    ): ResponseEntity<Void> {
        recurringBreakService.delete(user, id)
        return ResponseEntity.noContent().build()
    }
}
