package com.qleex.consent

import com.qleex.common.exception.BusinessRuleException
import com.qleex.common.response.ApiResponse
import com.qleex.consent.dto.BulkConsentDto
import com.qleex.consent.dto.ConsentPreferencesDto
import com.qleex.consent.dto.UpdateConsentDto
import com.qleex.consent.enums.ConsentDecision
import com.qleex.security.ClientIpResolver
import com.qleex.users.entity.User
import jakarta.servlet.http.HttpServletRequest
import jakarta.validation.Valid
import org.springframework.http.ResponseEntity
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.PutMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RestController

@RestController
class ConsentController(
    private val consentService: ConsentService,
    private val clientIpResolver: ClientIpResolver,
) {

    // --- Public (anonymous, X-Device-Id header) ---

    @GetMapping("/api/v1/public/consent")
    fun getPublic(request: HttpServletRequest): ResponseEntity<ApiResponse<ConsentPreferencesDto>> {
        val deviceId = request.getHeader(DEVICE_ID_HEADER)
        return ResponseEntity.ok(ApiResponse.success(consentService.getPreferences(deviceId, userId = null)))
    }

    @PutMapping("/api/v1/public/consent")
    fun updatePublic(
        @Valid @RequestBody dto: UpdateConsentDto,
        request: HttpServletRequest,
    ): ResponseEntity<ApiResponse<ConsentPreferencesDto>> {
        val deviceId = requireDeviceId(request)
        validateAnalyticsModeConsistency(dto)
        return ResponseEntity.ok(
            ApiResponse.success(consentService.updatePreferences(deviceId, null, dto, ip(request), ua(request))),
        )
    }

    @PostMapping("/api/v1/public/consent/preset")
    fun presetPublic(
        @Valid @RequestBody dto: BulkConsentDto,
        request: HttpServletRequest,
    ): ResponseEntity<ApiResponse<ConsentPreferencesDto>> {
        val deviceId = requireDeviceId(request)
        return ResponseEntity.ok(
            ApiResponse.success(consentService.applyPreset(deviceId, null, dto.preset, ip(request), ua(request))),
        )
    }

    // --- Authenticated (userId canonical, X-Device-Id optional) ---

    @GetMapping("/api/v1/app/consent")
    fun getAuth(
        @AuthenticationPrincipal user: User,
        request: HttpServletRequest,
    ): ResponseEntity<ApiResponse<ConsentPreferencesDto>> {
        val deviceId = request.getHeader(DEVICE_ID_HEADER)
        return ResponseEntity.ok(ApiResponse.success(consentService.getPreferences(deviceId, user.id)))
    }

    @PutMapping("/api/v1/app/consent")
    fun updateAuth(
        @AuthenticationPrincipal user: User,
        @Valid @RequestBody dto: UpdateConsentDto,
        request: HttpServletRequest,
    ): ResponseEntity<ApiResponse<ConsentPreferencesDto>> {
        val deviceId = resolveDeviceId(request, user)
        validateAnalyticsModeConsistency(dto)
        return ResponseEntity.ok(
            ApiResponse.success(consentService.updatePreferences(deviceId, user.id, dto, ip(request), ua(request))),
        )
    }

    @PostMapping("/api/v1/app/consent/preset")
    fun presetAuth(
        @AuthenticationPrincipal user: User,
        @Valid @RequestBody dto: BulkConsentDto,
        request: HttpServletRequest,
    ): ResponseEntity<ApiResponse<ConsentPreferencesDto>> {
        val deviceId = resolveDeviceId(request, user)
        return ResponseEntity.ok(
            ApiResponse.success(consentService.applyPreset(deviceId, user.id, dto.preset, ip(request), ua(request))),
        )
    }

    // --- Helpers ---

    private fun requireDeviceId(request: HttpServletRequest): String =
        request.getHeader(DEVICE_ID_HEADER)
            ?: throw BusinessRuleException("X-Device-Id header is required")

    /**
     * F94: Resolve the deviceId for an authenticated request. The earlier
     * fallback `?: "unknown"` collapsed every header-less request from any
     * user onto the same anonymous row, so the first user to write without
     * a header would create `("unknown", null)`, then a later authenticated
     * write attached `userId=A`, and the next authenticated write would
     * find the same `unknown` row already owned by user A and either
     * silently link user B's writes to A's row or hit a unique-key
     * violation.
     *
     * The per-user sentinel `user:<id>` is unique by construction and
     * keeps all of one user's anonymous-mode writes on a single row.
     * Real device IDs (UUIDs from the SDK) never collide with this prefix.
     */
    private fun resolveDeviceId(request: HttpServletRequest, user: User): String =
        request.getHeader(DEVICE_ID_HEADER) ?: "$DEVICE_ID_USER_PREFIX${user.id}"

    private fun validateAnalyticsModeConsistency(dto: UpdateConsentDto) {
        if (dto.analytics == ConsentDecision.GRANTED && dto.analyticsMode == null) {
            throw BusinessRuleException("analyticsMode required when analytics is GRANTED")
        }
    }

    private fun ip(request: HttpServletRequest): String? = clientIpResolver.resolve(request)
    private fun ua(request: HttpServletRequest): String? = request.getHeader("User-Agent")

    companion object {
        private const val DEVICE_ID_HEADER = "X-Device-Id"
        private const val DEVICE_ID_USER_PREFIX = "user:"
    }
}
