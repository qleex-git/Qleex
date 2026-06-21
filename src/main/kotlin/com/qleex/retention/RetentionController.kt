package com.qleex.retention

import com.qleex.common.response.ApiResponse
import com.qleex.retention.dto.RemindResultDto
import com.qleex.retention.dto.RetentionSummaryDto
import com.qleex.users.entity.User
import org.springframework.http.ResponseEntity
import org.springframework.security.access.prepost.PreAuthorize
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController

/** «Возврат клиентов» — master-facing win-back dashboard + one-tap manual remind. */
@RestController
@RequestMapping("/api/v1/app/masters/me/retention")
@PreAuthorize("hasRole('MASTER')")
class RetentionController(
    private val retentionService: RetentionService,
) {
    /** Recovered ₽ + counts for the period + how many at-risk clients are ready to remind now. */
    @GetMapping("/summary")
    fun summary(
        @AuthenticationPrincipal user: User,
        @RequestParam(defaultValue = "30") days: Int,
    ): ResponseEntity<ApiResponse<RetentionSummaryDto>> =
        ResponseEntity.ok(ApiResponse.success(retentionService.summary(user, days.coerceIn(1, 365))))

    /** One-tap win-back to all currently-eligible at-risk clients (cooldown/opt-out/quiet-hours honored). */
    @PostMapping("/remind")
    fun remind(
        @AuthenticationPrincipal user: User,
    ): ResponseEntity<ApiResponse<RemindResultDto>> =
        ResponseEntity.ok(ApiResponse.success(retentionService.remindAll(user)))
}
