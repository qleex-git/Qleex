package com.qleex.tax

import com.qleex.common.exception.NotFoundException
import com.qleex.common.response.ApiResponse
import com.qleex.users.entity.User
import jakarta.validation.Valid
import org.springframework.http.ResponseEntity
import org.springframework.security.access.prepost.PreAuthorize
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PutMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController

/**
 * Tier 2 #6 «Налоговая копилка». Every endpoint 404s while `app.tax.enabled` is off (hard kill-switch),
 * mirroring the inventory module. MASTER-only.
 */
@RestController
@RequestMapping("/api/v1/app/masters/me/tax")
@PreAuthorize("hasRole('MASTER')")
class TaxController(
    private val taxReserveService: TaxReserveService,
    private val properties: TaxProperties,
) {
    @GetMapping("/reserve")
    fun getReserve(@AuthenticationPrincipal user: User): ResponseEntity<ApiResponse<TaxReserveDto>> {
        requireEnabled()
        return ResponseEntity.ok(ApiResponse.success(taxReserveService.getReserve(user)))
    }

    @PutMapping("/settings")
    fun updateSettings(
        @AuthenticationPrincipal user: User,
        @Valid @RequestBody dto: UpdateTaxSettingsDto,
    ): ResponseEntity<ApiResponse<TaxReserveDto>> {
        requireEnabled()
        return ResponseEntity.ok(ApiResponse.success(taxReserveService.updateSettings(user, dto)))
    }

    private fun requireEnabled() {
        if (!properties.enabled) throw NotFoundException("Налоговая копилка недоступна")
    }
}
