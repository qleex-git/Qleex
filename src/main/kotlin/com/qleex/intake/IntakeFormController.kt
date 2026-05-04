package com.qleex.intake

import com.qleex.common.response.ApiResponse
import com.qleex.intake.dto.CreateIntakeFormDto
import com.qleex.intake.dto.IntakeFormDto
import com.qleex.intake.dto.IntakeResponseDto
import com.qleex.intake.dto.SubmitIntakeResponseDto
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
class IntakeFormController(private val intakeFormService: IntakeFormService) {

    // Master
    @PostMapping("/api/v1/app/masters/me/intake-forms")
    @PreAuthorize("hasRole('MASTER')")
    fun create(@AuthenticationPrincipal user: User, @Valid @RequestBody dto: CreateIntakeFormDto): ResponseEntity<ApiResponse<IntakeFormDto>> =
        ResponseEntity.status(HttpStatus.CREATED).body(ApiResponse.success(intakeFormService.create(user, dto)))

    @PutMapping("/api/v1/app/masters/me/intake-forms/{id}")
    @PreAuthorize("hasRole('MASTER')")
    fun update(@AuthenticationPrincipal user: User, @PathVariable id: UUID, @Valid @RequestBody dto: CreateIntakeFormDto): ResponseEntity<ApiResponse<IntakeFormDto>> =
        ResponseEntity.ok(ApiResponse.success(intakeFormService.update(user, id, dto)))

    @DeleteMapping("/api/v1/app/masters/me/intake-forms/{id}")
    @PreAuthorize("hasRole('MASTER')")
    fun delete(@AuthenticationPrincipal user: User, @PathVariable id: UUID): ResponseEntity<Void> {
        intakeFormService.delete(user, id)
        return ResponseEntity.noContent().build()
    }

    @GetMapping("/api/v1/app/masters/me/intake-forms")
    @PreAuthorize("hasRole('MASTER')")
    fun list(@AuthenticationPrincipal user: User): ResponseEntity<ApiResponse<List<IntakeFormDto>>> =
        ResponseEntity.ok(ApiResponse.success(intakeFormService.list(user)))

    @GetMapping("/api/v1/app/masters/me/bookings/{bookingId}/intake")
    @PreAuthorize("hasRole('MASTER')")
    fun getResponse(@AuthenticationPrincipal user: User, @PathVariable bookingId: UUID): ResponseEntity<ApiResponse<IntakeResponseDto?>> =
        ResponseEntity.ok(ApiResponse.success(intakeFormService.getResponseForMaster(user, bookingId)))

    // Client — F40: explicit role guard. Service-side ownership check on
    // booking.client.id == user.id remains the primary control.
    @GetMapping("/api/v1/app/bookings/{bookingId}/intake-form")
    @PreAuthorize("hasRole('CLIENT')")
    fun getForm(@AuthenticationPrincipal user: User, @PathVariable bookingId: UUID): ResponseEntity<ApiResponse<IntakeFormDto?>> =
        ResponseEntity.ok(ApiResponse.success(intakeFormService.getFormForBooking(user, bookingId)))

    @PostMapping("/api/v1/app/bookings/{bookingId}/intake-response")
    @PreAuthorize("hasRole('CLIENT')")
    fun submit(@AuthenticationPrincipal user: User, @PathVariable bookingId: UUID, @Valid @RequestBody dto: SubmitIntakeResponseDto): ResponseEntity<ApiResponse<IntakeResponseDto>> =
        ResponseEntity.status(HttpStatus.CREATED).body(ApiResponse.success(intakeFormService.submitResponse(user, bookingId, dto)))
}
