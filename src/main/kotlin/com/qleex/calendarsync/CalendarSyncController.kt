package com.qleex.calendarsync

import com.qleex.calendarsync.dto.CalendarSyncAccountDto
import com.qleex.calendarsync.dto.ConnectCalendarDto
import com.qleex.common.response.ApiResponse
import com.qleex.users.entity.User
import jakarta.validation.Valid
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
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
 * T2.2 — master-facing external-calendar connection management. The whole controller is gated by
 * `app.calendarsync.enabled` via @ConditionalOnProperty: when the feature is off the bean isn't created,
 * so every route 404s (matches the inventory/identity feature-controller convention — the FE flag and
 * this server gate move together).
 */
@RestController
@RequestMapping("/api/v1/app/masters/me/calendar-sync")
@PreAuthorize("hasRole('MASTER')")
@ConditionalOnProperty(prefix = "app.calendarsync", name = ["enabled"], havingValue = "true")
class CalendarSyncController(
    private val service: CalendarSyncService,
) {
    /** The master's connected calendars (credentials never returned). */
    @GetMapping
    fun list(@AuthenticationPrincipal user: User): ResponseEntity<ApiResponse<List<CalendarSyncAccountDto>>> =
        ResponseEntity.ok(ApiResponse.success(service.list(user)))

    /** Connect an external calendar (credential encrypted; validated by a first pull for PULL/BOTH). */
    @PostMapping("/connect")
    fun connect(
        @AuthenticationPrincipal user: User,
        @Valid @RequestBody dto: ConnectCalendarDto,
    ): ResponseEntity<ApiResponse<CalendarSyncAccountDto>> =
        ResponseEntity.ok(ApiResponse.success(service.connect(user, dto)))

    /** Disconnect a calendar + remove its synced blocks. */
    @DeleteMapping("/{id}")
    fun disconnect(@AuthenticationPrincipal user: User, @PathVariable id: UUID): ResponseEntity<ApiResponse<Nothing?>> {
        service.disconnect(user, id)
        return ResponseEntity.ok(ApiResponse.success(null))
    }

    /** Trigger an immediate pull for one connected calendar. */
    @PostMapping("/{id}/sync")
    fun syncNow(@AuthenticationPrincipal user: User, @PathVariable id: UUID): ResponseEntity<ApiResponse<PullOutcome>> =
        ResponseEntity.ok(ApiResponse.success(service.syncNow(user, id)))
}
