package com.qleex.payments.payout

import com.qleex.common.response.ApiResponse
import com.qleex.masters.MasterProfileService
import com.qleex.payments.PaymentsFeatureFlag
import com.qleex.payments.payout.dto.PayoutDto
import com.qleex.payments.payout.dto.PayoutSettingsDto
import com.qleex.payments.payout.dto.PayoutSummaryDto
import com.qleex.payments.payout.dto.UpdatePayoutSettingsDto
import com.qleex.users.entity.User
import jakarta.validation.Valid
import org.springframework.data.domain.Page
import org.springframework.http.ResponseEntity
import org.springframework.security.access.prepost.PreAuthorize
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.PutMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController

@RestController
@RequestMapping("/api/v1/app/masters/me")
class PayoutController(
    private val payoutService: PayoutService,
    private val masterProfileService: MasterProfileService,
    private val paymentsFlag: PaymentsFeatureFlag,
) {

    @GetMapping("/payouts")
    @PreAuthorize("hasRole('MASTER')")
    fun getPayouts(
        @AuthenticationPrincipal user: User,
        @RequestParam(defaultValue = "0") page: Int,
        @RequestParam(defaultValue = "20") size: Int,
    ): ResponseEntity<ApiResponse<Page<PayoutDto>>> {
        val master = masterProfileService.getMasterProfileByUser(user)
        return ResponseEntity.ok(ApiResponse.success(payoutService.getPayoutsForMaster(master.id!!, page, size)))
    }

    @GetMapping("/payouts/summary")
    @PreAuthorize("hasRole('MASTER')")
    fun getPayoutSummary(
        @AuthenticationPrincipal user: User,
    ): ResponseEntity<ApiResponse<PayoutSummaryDto>> {
        val master = masterProfileService.getMasterProfileByUser(user)
        return ResponseEntity.ok(ApiResponse.success(payoutService.getPayoutSummary(master.id!!)))
    }

    @GetMapping("/payout-settings")
    @PreAuthorize("hasRole('MASTER')")
    fun getPayoutSettings(
        @AuthenticationPrincipal user: User,
    ): ResponseEntity<ApiResponse<PayoutSettingsDto?>> {
        val master = masterProfileService.getMasterProfileByUser(user)
        return ResponseEntity.ok(ApiResponse.success(payoutService.getPayoutSettings(master.id!!)))
    }

    @PutMapping("/payout-settings")
    @PreAuthorize("hasRole('MASTER')")
    fun updatePayoutSettings(
        @AuthenticationPrincipal user: User,
        @Valid @RequestBody dto: UpdatePayoutSettingsDto,
    ): ResponseEntity<ApiResponse<PayoutSettingsDto>> {
        paymentsFlag.require()
        val master = masterProfileService.getMasterProfileByUser(user)
        val result = payoutService.updatePayoutSettings(master.id!!, user.id!!, dto, master)
        return ResponseEntity.ok(ApiResponse.success(result))
    }

    @PostMapping("/payout-settings/validate")
    @PreAuthorize("hasRole('MASTER')")
    fun validatePayoutSettings(
        @Valid @RequestBody dto: UpdatePayoutSettingsDto,
    ): ResponseEntity<ApiResponse<String>> {
        paymentsFlag.require()
        payoutService.validateSettingsDto(dto)
        return ResponseEntity.ok(ApiResponse.success("Valid"))
    }
}
