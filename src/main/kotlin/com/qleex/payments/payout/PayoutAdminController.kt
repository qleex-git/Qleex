package com.qleex.payments.payout

import com.qleex.common.response.ApiResponse
import com.qleex.payments.payout.dto.PayoutDto
import com.qleex.payments.payout.enums.PayoutStatus
import com.qleex.users.entity.User
import org.springframework.data.domain.Page
import org.springframework.data.domain.PageRequest
import org.springframework.data.domain.Sort
import org.springframework.http.ResponseEntity
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.web.bind.annotation.*
import java.time.Instant
import java.util.UUID

@RestController
@RequestMapping("/api/v1/admin/payouts")
class PayoutAdminController(
    private val payoutService: PayoutService,
) {
    @GetMapping
    fun listPayouts(
        @RequestParam status: PayoutStatus?,
        @RequestParam masterId: UUID?,
        @RequestParam from: Instant?,
        @RequestParam to: Instant?,
        @RequestParam(defaultValue = "0") page: Int,
        @RequestParam(defaultValue = "20") size: Int,
    ): ResponseEntity<ApiResponse<Page<PayoutDto>>> {
        val pageable = PageRequest.of(page, size, Sort.by(Sort.Direction.DESC, "createdAt"))
        return ResponseEntity.ok(ApiResponse.success(payoutService.getPayoutsFiltered(status, masterId, from, to, pageable)))
    }

    @GetMapping("/{id}")
    fun getPayoutDetail(
        @PathVariable id: UUID,
    ): ResponseEntity<ApiResponse<PayoutDto>> {
        return ResponseEntity.ok(ApiResponse.success(payoutService.getPayoutById(id)))
    }

    @PostMapping("/{id}/retry")
    fun retryPayout(
        @PathVariable id: UUID,
        @AuthenticationPrincipal user: User,
    ): ResponseEntity<ApiResponse<PayoutDto>> {
        val payout = payoutService.retryFailedPayout(id, user.id!!)
        return ResponseEntity.ok(ApiResponse.success(PayoutDto(
            id = payout.id!!,
            paymentId = payout.payment.id!!,
            grossAmountKopecks = payout.grossAmountKopecks,
            grossAmount = payout.grossAmountKopecks / 100,
            platformFeeKopecks = payout.platformFeeKopecks,
            platformFee = payout.platformFeeKopecks / 100,
            netAmountKopecks = payout.netAmountKopecks,
            netAmount = payout.netAmountKopecks / 100,
            status = payout.status,
            flowType = payout.providerFlowType,
            availableAt = payout.availableAt,
            scheduledAt = payout.scheduledAt,
            processedAt = payout.processedAt,
            attemptNo = payout.attemptNo,
            errorMessage = payout.errorMessage,
            createdAt = payout.createdAt,
        )))
    }

    @GetMapping("/stats")
    fun getStats(): ResponseEntity<ApiResponse<PayoutStatsDto>> {
        return ResponseEntity.ok(ApiResponse.success(payoutService.getPayoutStats()))
    }

    @PostMapping("/masters/{masterId}/payout-settings/verify")
    fun verifySettings(
        @PathVariable masterId: UUID,
        @AuthenticationPrincipal user: User,
    ): ResponseEntity<ApiResponse<String>> {
        payoutService.verifySettings(masterId, user.id!!)
        return ResponseEntity.ok(ApiResponse.success("Settings verified"))
    }

    @PostMapping("/masters/{masterId}/payout-settings/reject")
    fun rejectSettings(
        @PathVariable masterId: UUID,
        @AuthenticationPrincipal user: User,
        @RequestParam reason: String?,
    ): ResponseEntity<ApiResponse<String>> {
        payoutService.rejectSettings(masterId, user.id!!, reason)
        return ResponseEntity.ok(ApiResponse.success("Settings rejected"))
    }
}
