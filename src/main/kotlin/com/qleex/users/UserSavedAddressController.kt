package com.qleex.users

import com.qleex.common.response.ApiResponse
import com.qleex.users.dto.SavedAddressDto
import com.qleex.users.dto.UpsertSavedAddressDto
import com.qleex.users.entity.User
import jakarta.validation.Valid
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.web.bind.annotation.DeleteMapping
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.PutMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController
import java.util.UUID

/**
 * `/api/v1/app/me/addresses` — client's personal saved addresses.
 *
 * Every method derives `user` from @AuthenticationPrincipal so the
 * caller cannot ask about other users' addresses.
 */
@RestController
@RequestMapping("/api/v1/app/me/addresses")
class UserSavedAddressController(
    private val service: UserSavedAddressService,
) {
    @GetMapping
    fun list(
        @AuthenticationPrincipal user: User,
    ): ResponseEntity<ApiResponse<List<SavedAddressDto>>> =
        ResponseEntity.ok(ApiResponse.success(service.list(user)))

    @PostMapping
    fun create(
        @AuthenticationPrincipal user: User,
        @Valid @RequestBody dto: UpsertSavedAddressDto,
    ): ResponseEntity<ApiResponse<SavedAddressDto>> =
        ResponseEntity.status(HttpStatus.CREATED)
            .body(ApiResponse.success(service.create(user, dto)))

    @PutMapping("/{id}")
    fun update(
        @AuthenticationPrincipal user: User,
        @PathVariable id: UUID,
        @Valid @RequestBody dto: UpsertSavedAddressDto,
    ): ResponseEntity<ApiResponse<SavedAddressDto>> =
        ResponseEntity.ok(ApiResponse.success(service.update(user, id, dto)))

    @DeleteMapping("/{id}")
    fun delete(
        @AuthenticationPrincipal user: User,
        @PathVariable id: UUID,
    ): ResponseEntity<Void> {
        service.delete(user, id)
        return ResponseEntity.noContent().build()
    }

    /**
     * Re-bookable place: copy a master's studio into the client's saved
     * addresses after a COMPLETED booking. See
     * [UserSavedAddressService.saveFromBooking] for the gates.
     */
    @PostMapping("/from-booking/{bookingId}")
    fun saveFromBooking(
        @AuthenticationPrincipal user: User,
        @PathVariable bookingId: UUID,
    ): ResponseEntity<ApiResponse<SavedAddressDto>> =
        ResponseEntity.status(HttpStatus.CREATED)
            .body(ApiResponse.success(service.saveFromBooking(user, bookingId)))
}
