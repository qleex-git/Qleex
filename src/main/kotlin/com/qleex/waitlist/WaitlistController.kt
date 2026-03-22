package com.qleex.waitlist

import com.qleex.common.response.ApiResponse
import com.qleex.users.entity.User
import com.qleex.waitlist.dto.AddToWaitlistDto
import com.qleex.waitlist.dto.WaitlistEntryDto
import jakarta.validation.Valid
import org.springframework.http.ResponseEntity
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.web.bind.annotation.*
import java.util.UUID

@RestController
@RequestMapping("/api/v1/app/waitlist")
class WaitlistController(
    private val waitlistService: WaitlistService,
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
}
