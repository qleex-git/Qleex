package com.qleex.payments.payout

import com.qleex.audit.AdminAuditService
import com.qleex.common.response.ApiResponse
import com.qleex.payments.payout.dto.PayoutDto
import com.qleex.payments.payout.dto.PayoutSettingsDto
import com.qleex.payments.payout.dto.RejectPayoutSettingsDto
import com.qleex.payments.payout.dto.RetryPayoutDto
import com.qleex.payments.payout.enums.PayoutStatus
import com.qleex.users.entity.User
import jakarta.servlet.http.HttpServletRequest
import jakarta.validation.Valid
import org.springframework.data.domain.Page
import org.springframework.data.domain.PageRequest
import org.springframework.data.domain.Sort
import org.springframework.http.ResponseEntity
import org.springframework.security.access.prepost.PreAuthorize
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController
import java.time.Instant
import java.util.UUID

@RestController
@RequestMapping("/api/v1/admin/payouts")
class PayoutAdminController(
    private val payoutService: PayoutService,
    private val adminAuditService: AdminAuditService,
) {
    @GetMapping
    @PreAuthorize("hasAuthority('PERM_VIEW_PAYOUTS')")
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
    @PreAuthorize("hasAuthority('PERM_VIEW_PAYOUTS')")
    fun getPayoutDetail(
        @PathVariable id: UUID,
        @AuthenticationPrincipal actor: User,
        request: HttpServletRequest,
    ): ResponseEntity<ApiResponse<PayoutDto>> {
        adminAuditService.logSensitiveRead(
            action = "VIEW_PAYOUT_DETAIL", actor = actor, request = request,
            entityType = "PAYOUT", entityId = id.toString(),
        )
        return ResponseEntity.ok(ApiResponse.success(payoutService.getPayoutById(id)))
    }

    @PostMapping("/{id}/retry")
    @PreAuthorize("hasAuthority('PERM_RETRY_PAYOUT')")
    fun retryPayout(
        @PathVariable id: UUID,
        @Valid @RequestBody dto: RetryPayoutDto,
        @AuthenticationPrincipal user: User,
        request: HttpServletRequest,
    ): ResponseEntity<ApiResponse<PayoutDto>> {
        adminAuditService.logDangerousAction(
            action = "RETRY_PAYOUT", actor = user, request = request,
            entityType = "PAYOUT", entityId = id.toString(), reason = dto.reason.trim(),
        )
        val payout = payoutService.retryFailedPayout(id, user.id!!)
        return ResponseEntity.ok(ApiResponse.success(PayoutDto(
            id = payout.id!!,
            paymentId = payout.payment.id!!,
            grossAmountKopecks = payout.grossAmountKopecks,
            grossAmount = (payout.grossAmountKopecks / 100).toInt(),
            platformFeeKopecks = payout.platformFeeKopecks,
            platformFee = (payout.platformFeeKopecks / 100).toInt(),
            netAmountKopecks = payout.netAmountKopecks,
            netAmount = (payout.netAmountKopecks / 100).toInt(),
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
    @PreAuthorize("hasAuthority('PERM_VIEW_PAYOUT_STATS')")
    fun getStats(): ResponseEntity<ApiResponse<PayoutStatsDto>> = ResponseEntity.ok(ApiResponse.success(payoutService.getPayoutStats()))

    @GetMapping("/masters/{masterId}/payout-settings")
    @PreAuthorize("hasAuthority('PERM_VERIFY_PAYOUT_SETTINGS')")
    fun getPayoutSettings(
        @PathVariable masterId: UUID,
        @AuthenticationPrincipal actor: User,
        request: HttpServletRequest,
    ): ResponseEntity<ApiResponse<PayoutSettingsDto?>> {
        adminAuditService.logSensitiveRead(
            action = "VIEW_PAYOUT_SETTINGS", actor = actor, request = request,
            entityType = "PAYOUT_SETTINGS", entityId = masterId.toString(),
        )
        return ResponseEntity.ok(ApiResponse.success(payoutService.getPayoutSettings(masterId)))
    }

    @PostMapping("/masters/{masterId}/payout-settings/verify")
    @PreAuthorize("hasAuthority('PERM_VERIFY_PAYOUT_SETTINGS')")
    fun verifySettings(
        @PathVariable masterId: UUID,
        @AuthenticationPrincipal user: User,
        request: HttpServletRequest,
    ): ResponseEntity<ApiResponse<String>> {
        payoutService.verifySettings(masterId, user.id!!)
        adminAuditService.logWriteAction(
            action = "VERIFY_PAYOUT_SETTINGS", actor = user, request = request,
            entityType = "PAYOUT_SETTINGS", entityId = masterId.toString(),
        )
        return ResponseEntity.ok(ApiResponse.success("Settings verified"))
    }

    @PostMapping("/masters/{masterId}/payout-settings/reject")
    @PreAuthorize("hasAuthority('PERM_REJECT_PAYOUT_SETTINGS')")
    fun rejectSettings(
        @PathVariable masterId: UUID,
        @AuthenticationPrincipal user: User,
        @Valid @RequestBody dto: RejectPayoutSettingsDto,
        request: HttpServletRequest,
    ): ResponseEntity<ApiResponse<String>> {
        adminAuditService.logDangerousAction(
            action = "REJECT_PAYOUT_SETTINGS", actor = user, request = request,
            entityType = "PAYOUT_SETTINGS", entityId = masterId.toString(), reason = dto.reason.trim(),
        )
        payoutService.rejectSettings(masterId, user.id!!, dto.reason.trim())
        return ResponseEntity.ok(ApiResponse.success("Settings rejected"))
    }
}
