package com.qleex.trust

import com.qleex.common.response.ApiResponse
import com.qleex.trust.dto.AbuseReportDto
import com.qleex.trust.dto.CreateAbuseReportDto
import com.qleex.users.entity.User
import jakarta.validation.Valid
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController

/** User-facing abuse/safety reporting. Any authenticated user can submit; rate-limited server-side. */
@RestController
@RequestMapping("/api/v1/app/abuse-reports")
class AbuseReportController(
    private val abuseReportService: AbuseReportService,
) {
    @PostMapping
    fun submit(
        @AuthenticationPrincipal user: User,
        @Valid @RequestBody dto: CreateAbuseReportDto,
    ): ResponseEntity<ApiResponse<AbuseReportDto>> =
        ResponseEntity.status(HttpStatus.CREATED).body(ApiResponse.success(abuseReportService.submit(user, dto)))
}
