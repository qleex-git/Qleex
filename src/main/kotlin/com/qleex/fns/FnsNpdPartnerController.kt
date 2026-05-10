package com.qleex.fns

import com.qleex.common.response.ApiResponse
import com.qleex.fns.dto.FnsBindIntentResponse
import com.qleex.fns.dto.FnsPartnerStatusDto
import com.qleex.users.entity.User
import jakarta.servlet.http.HttpServletRequest
import org.springframework.http.ResponseEntity
import org.springframework.security.access.prepost.PreAuthorize
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.web.bind.annotation.DeleteMapping
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController

/**
 * HTTP surface for ФНС НПД partner integration on the master side.
 *
 * Three endpoints:
 *   POST /api/v1/app/masters/me/fns/bind/intent — start «Мой налог» bind
 *   GET  /api/v1/app/masters/me/fns/status     — current partnership status
 *   DELETE /api/v1/app/masters/me/fns/bind     — cancel intent / unbind
 *
 * All MASTER-only. Booking-side automatic чек registration is handled by
 * BookingService → FnsNpdPartnerService.registerIncome (forthcoming, gated
 * on FnsNpdProperties.isPartnerCertConfigured).
 */
@RestController
@RequestMapping("/api/v1/app/masters/me/fns")
class FnsNpdPartnerController(
    private val partnerService: FnsNpdPartnerService,
) {
    @PostMapping("/bind/intent")
    @PreAuthorize("hasRole('MASTER')")
    fun startBindIntent(
        @AuthenticationPrincipal user: User,
        request: HttpServletRequest,
    ): ResponseEntity<ApiResponse<FnsBindIntentResponse>> =
        ResponseEntity.ok(ApiResponse.success(partnerService.startBindIntent(user, request)))

    @GetMapping("/status")
    @PreAuthorize("hasRole('MASTER')")
    fun status(
        @AuthenticationPrincipal user: User,
    ): ResponseEntity<ApiResponse<FnsPartnerStatusDto>> =
        ResponseEntity.ok(ApiResponse.success(partnerService.status(user)))

    @DeleteMapping("/bind")
    @PreAuthorize("hasRole('MASTER')")
    fun cancelBind(
        @AuthenticationPrincipal user: User,
        request: HttpServletRequest,
    ): ResponseEntity<ApiResponse<FnsPartnerStatusDto>> =
        ResponseEntity.ok(ApiResponse.success(partnerService.cancelBind(user, request)))
}
