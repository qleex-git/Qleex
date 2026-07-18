package com.qleex.citywaitlist

import com.qleex.citywaitlist.dto.CityWaitlistSubscribeRequest
import com.qleex.citywaitlist.dto.CityWaitlistSubscriptionDto
import com.qleex.common.response.ApiResponse
import com.qleex.users.entity.User
import jakarta.validation.Valid
import org.springframework.http.ResponseEntity
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController

/**
 * `POST /api/v1/public/city-waitlist` — permitAll (see [com.qleex.security.SecurityConfig], the
 * blanket rule for the `/api/v1/public/` prefix). A visitor on an empty catalog for a city with no
 * masters asks to be notified when masters appear. Anonymous is allowed; an authenticated caller's
 * id is captured from the JWT principal when present — the public route still runs `JwtAuthFilter`,
 * it just doesn't REQUIRE a token, so `@AuthenticationPrincipal User?` is populated for signed-in
 * callers and null otherwise.
 */
@RestController
@RequestMapping("/api/v1/public/city-waitlist")
class CityWaitlistController(
    private val cityWaitlistService: CityWaitlistService,
) {
    @PostMapping
    fun subscribe(
        @AuthenticationPrincipal user: User?,
        @Valid @RequestBody request: CityWaitlistSubscribeRequest,
    ): ResponseEntity<ApiResponse<CityWaitlistSubscriptionDto>> {
        val dto = cityWaitlistService.subscribe(
            userId = user?.id,
            cityName = request.cityName,
            citySlug = request.citySlug,
            query = request.query,
        )
        return ResponseEntity.ok(ApiResponse.success(dto))
    }
}
