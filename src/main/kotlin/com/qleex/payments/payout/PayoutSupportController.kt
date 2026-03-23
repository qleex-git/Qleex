package com.qleex.payments.payout

import com.qleex.common.response.ApiResponse
import com.qleex.payments.payout.dto.PayoutDto
import org.springframework.data.domain.Page
import org.springframework.data.domain.PageRequest
import org.springframework.data.domain.Sort
import org.springframework.http.ResponseEntity
import org.springframework.security.access.prepost.PreAuthorize
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController
import java.util.UUID

@RestController
@RequestMapping("/api/v1/support/payouts")
class PayoutSupportController(
    private val payoutService: PayoutService,
) {
    @GetMapping
    @PreAuthorize("hasAuthority('PERM_VIEW_PAYOUTS')")
    fun searchPayouts(
        @RequestParam masterId: UUID?,
        @RequestParam bookingId: UUID?,
        @RequestParam(defaultValue = "0") page: Int,
        @RequestParam(defaultValue = "20") size: Int,
    ): ResponseEntity<ApiResponse<Page<PayoutDto>>> {
        val pageable = PageRequest.of(page, size, Sort.by(Sort.Direction.DESC, "createdAt"))
        return ResponseEntity.ok(ApiResponse.success(payoutService.getPayoutsForSupport(masterId, bookingId, pageable)))
    }
}
