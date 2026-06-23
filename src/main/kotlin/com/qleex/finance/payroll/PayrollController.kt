package com.qleex.finance.payroll

import com.qleex.common.response.ApiResponse
import com.qleex.finance.payroll.dto.PayrollConfigDto
import com.qleex.finance.payroll.dto.PayrollStatementDto
import com.qleex.finance.payroll.dto.StaffPayrollRowDto
import com.qleex.finance.payroll.dto.UpsertPayrollConfigDto
import com.qleex.users.entity.User
import jakarta.validation.Valid
import org.springframework.format.annotation.DateTimeFormat
import org.springframework.http.ResponseEntity
import org.springframework.security.access.prepost.PreAuthorize
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.PutMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController
import java.time.Instant
import java.util.UUID

/**
 * #11 финмодуль — Фаза 4 ЗП. Salon-owner only. Ownership is enforced in [PayrollService] via
 * `salonRepository.findByOwnerId(user.id)` + a per-staff salon match (there is no SALON_OWNER Spring
 * role — SALON_OWNER is a MasterProfileType). Gated by app.finance.payroll.enabled (404 when off).
 */
@RestController
@RequestMapping("/api/v1/app/masters/me/payroll")
@PreAuthorize("hasRole('MASTER')")
class PayrollController(
    private val payrollService: PayrollService,
) {

    @GetMapping("/staff")
    fun staff(@AuthenticationPrincipal user: User): ResponseEntity<ApiResponse<List<StaffPayrollRowDto>>> =
        ResponseEntity.ok(ApiResponse.success(payrollService.listStaff(user)))

    @PutMapping("/staff/{salonMasterId}/config")
    fun setConfig(
        @AuthenticationPrincipal user: User,
        @PathVariable salonMasterId: UUID,
        @Valid @RequestBody dto: UpsertPayrollConfigDto,
    ): ResponseEntity<ApiResponse<PayrollConfigDto>> =
        ResponseEntity.ok(ApiResponse.success(payrollService.upsertConfig(user, salonMasterId, dto)))

    @PostMapping("/statements")
    fun generate(
        @AuthenticationPrincipal user: User,
        @RequestParam salonMasterId: UUID,
        @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) from: Instant,
        @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) to: Instant,
    ): ResponseEntity<ApiResponse<PayrollStatementDto>> =
        ResponseEntity.ok(ApiResponse.success(payrollService.generateStatement(user, salonMasterId, from, to)))

    @GetMapping("/statements")
    fun statements(
        @AuthenticationPrincipal user: User,
        @RequestParam salonMasterId: UUID,
    ): ResponseEntity<ApiResponse<List<PayrollStatementDto>>> =
        ResponseEntity.ok(ApiResponse.success(payrollService.listStatements(user, salonMasterId)))
}
