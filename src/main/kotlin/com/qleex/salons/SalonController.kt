package com.qleex.salons

import com.qleex.common.response.ApiResponse
import com.qleex.salons.dto.CreateSalonDto
import com.qleex.salons.dto.SalonDto
import com.qleex.salons.dto.UpdateSalonDto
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
import org.springframework.web.bind.annotation.RestController
import java.util.UUID

@RestController
class SalonController(
    private val salonService: SalonService,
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
}
