package com.qleex.waitlist

import com.qleex.bookings.dto.BookingDto
import com.qleex.common.response.ApiResponse
import com.qleex.users.entity.User
import com.qleex.waitlist.dto.AddToWaitlistDto
import com.qleex.waitlist.dto.WaitlistEntryDto
import jakarta.validation.Valid
import org.springframework.http.ResponseEntity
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
@RequestMapping("/api/v1/app/waitlist")
class WaitlistController(
    private val waitlistService: WaitlistService,
    private val claimService: WaitlistClaimService,
) {

    @PostMapping
    fun addToWaitlist(
        @AuthenticationPrincipal user: User,
        @Valid @RequestBody dto: AddToWaitlistDto,
    ): ResponseEntity<ApiResponse<WaitlistEntryDto>> =
        ResponseEntity.ok(ApiResponse.success(waitlistService.addToWaitlist(user, dto)))

    @GetMapping
    fun getMyWaitlist(
        @AuthenticationPrincipal user: User,
    ): ResponseEntity<ApiResponse<List<WaitlistEntryDto>>> =
        ResponseEntity.ok(ApiResponse.success(waitlistService.getMyWaitlist(user)))

    @DeleteMapping("/{id}")
    fun removeFromWaitlist(
        @AuthenticationPrincipal user: User,
        @PathVariable id: UUID,
    ): ResponseEntity<ApiResponse<Nothing?>> {
        waitlistService.removeFromWaitlist(user, id)
        return ResponseEntity.ok(ApiResponse.success(null))
    }

    /** #12 Инкр.3 — race-safe one-tap claim of an OFFERED slot → books the client. */
    @PostMapping("/{id}/claim")
    fun claimOffer(
        @AuthenticationPrincipal user: User,
        @PathVariable id: UUID,
    ): ResponseEntity<ApiResponse<BookingDto>> =
        ResponseEntity.ok(ApiResponse.success(claimService.claim(user, id)))
}
