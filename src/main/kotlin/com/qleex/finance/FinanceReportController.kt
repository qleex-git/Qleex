package com.qleex.finance

import com.qleex.common.response.ApiResponse
import com.qleex.finance.dto.MonthlyPnlPointDto
import com.qleex.finance.dto.ProfitLossDto
import com.qleex.users.entity.User
import jakarta.validation.constraints.Max
import jakarta.validation.constraints.Min
import org.springframework.format.annotation.DateTimeFormat
import org.springframework.http.ResponseEntity
import org.springframework.security.access.prepost.PreAuthorize
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.validation.annotation.Validated
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController
import java.time.Instant

/** #11 финмодуль — P&L report. Gated by app.finance.expenses.enabled (404 when off). */
@Validated
@RestController
@RequestMapping("/api/v1/app/masters/me/finance")
@PreAuthorize("hasRole('MASTER')")
class FinanceReportController(
    private val financeReportService: FinanceReportService,
) {

    @GetMapping("/pnl")
    fun profitLoss(
        @AuthenticationPrincipal user: User,
        @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) from: Instant,
        @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) to: Instant,
    ): ResponseEntity<ApiResponse<ProfitLossDto>> =
        ResponseEntity.ok(ApiResponse.success(financeReportService.profitLoss(user, from, to)))

    /** Net-profit trend (last N calendar months, default 12) for the dashboard sparkline. */
    @GetMapping("/pnl/monthly")
    fun monthly(
        @AuthenticationPrincipal user: User,
        @RequestParam(defaultValue = "12") @Min(1) @Max(24) months: Int,
    ): ResponseEntity<ApiResponse<List<MonthlyPnlPointDto>>> =
        ResponseEntity.ok(ApiResponse.success(financeReportService.monthlyNet(user, months)))
}
