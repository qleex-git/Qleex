package com.qleex.finance

import com.qleex.common.response.ApiResponse
import com.qleex.finance.dto.ExpenseDto
import com.qleex.finance.dto.UpsertExpenseDto
import com.qleex.users.entity.User
import jakarta.validation.Valid
import org.springframework.format.annotation.DateTimeFormat
import org.springframework.http.ResponseEntity
import org.springframework.security.access.prepost.PreAuthorize
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.web.bind.annotation.DeleteMapping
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

/** #11 финмодуль — master expenses. Gated by app.finance.expenses.enabled (404 when off). */
@RestController
@RequestMapping("/api/v1/app/masters/me/expenses")
@PreAuthorize("hasRole('MASTER')")
class ExpenseController(
    private val expenseService: ExpenseService,
) {

    @GetMapping
    fun list(
        @AuthenticationPrincipal user: User,
        @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) from: Instant,
        @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) to: Instant,
    ): ResponseEntity<ApiResponse<List<ExpenseDto>>> =
        ResponseEntity.ok(ApiResponse.success(expenseService.listExpenses(user, from, to)))

    @PostMapping
    fun create(
        @AuthenticationPrincipal user: User,
        @Valid @RequestBody dto: UpsertExpenseDto,
    ): ResponseEntity<ApiResponse<ExpenseDto>> =
        ResponseEntity.ok(ApiResponse.success(expenseService.createExpense(user, dto)))

    @PutMapping("/{id}")
    fun update(
        @AuthenticationPrincipal user: User,
        @PathVariable id: UUID,
        @Valid @RequestBody dto: UpsertExpenseDto,
    ): ResponseEntity<ApiResponse<ExpenseDto>> =
        ResponseEntity.ok(ApiResponse.success(expenseService.updateExpense(user, id, dto)))

    @DeleteMapping("/{id}")
    fun delete(@AuthenticationPrincipal user: User, @PathVariable id: UUID): ResponseEntity<ApiResponse<Nothing?>> {
        expenseService.deleteExpense(user, id)
        return ResponseEntity.ok(ApiResponse.success(null))
    }
}
