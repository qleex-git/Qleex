package com.qleex.legal

import com.qleex.common.response.ApiResponse
import com.qleex.legal.dto.LegalDocumentDto
import com.qleex.legal.dto.RecordAcceptancesRequest
import com.qleex.legal.dto.UserLegalAcceptanceDto
import com.qleex.legal.enums.LegalDocumentType
import com.qleex.users.entity.User
import jakarta.servlet.http.HttpServletRequest
import jakarta.validation.Valid
import org.springframework.http.ResponseEntity
import org.springframework.security.access.prepost.PreAuthorize
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController

/**
 * HTTP surface for legal-document discovery + acceptance.
 *
 * Public:
 *   GET  /api/v1/public/legal/documents?locale=ru   — current versions per type
 *
 * Authenticated:
 *   GET  /api/v1/app/legal/acceptances              — current user's acceptance log
 *   POST /api/v1/app/legal/acceptances              — accept N documents atomically
 *   GET  /api/v1/app/legal/required                  — types whose current version this user has not yet accepted
 */
@RestController
class LegalController(
    private val legalDocumentService: LegalDocumentService,
) {
    @GetMapping("/api/v1/public/legal/documents")
    fun listCurrentDocuments(
        @RequestParam(defaultValue = "ru") locale: String,
    ): ResponseEntity<ApiResponse<List<LegalDocumentDto>>> {
        val docs = legalDocumentService.getCurrentDocuments(locale)
        return ResponseEntity.ok(ApiResponse.success(docs))
    }

    @GetMapping("/api/v1/app/legal/acceptances")
    @PreAuthorize("isAuthenticated()")
    fun myAcceptances(
        @AuthenticationPrincipal actor: User,
    ): ResponseEntity<ApiResponse<List<UserLegalAcceptanceDto>>> {
        val acceptances = legalDocumentService.getUserAcceptances(actor.id!!)
        return ResponseEntity.ok(ApiResponse.success(acceptances))
    }

    @PostMapping("/api/v1/app/legal/acceptances")
    @PreAuthorize("isAuthenticated()")
    fun recordAcceptances(
        @Valid @RequestBody request: RecordAcceptancesRequest,
        @AuthenticationPrincipal actor: User,
        httpRequest: HttpServletRequest,
    ): ResponseEntity<ApiResponse<List<UserLegalAcceptanceDto>>> {
        val recorded = legalDocumentService.recordAcceptance(
            userId = actor.id!!,
            documentIds = request.documentIds,
            request = httpRequest,
        )
        return ResponseEntity.ok(ApiResponse.success(recorded))
    }

    @GetMapping("/api/v1/app/legal/required")
    @PreAuthorize("isAuthenticated()")
    fun requiredReacceptance(
        @AuthenticationPrincipal actor: User,
        @RequestParam(defaultValue = "ru") locale: String,
    ): ResponseEntity<ApiResponse<Set<LegalDocumentType>>> {
        val required = legalDocumentService.requiresReacceptance(actor.id!!, locale)
        return ResponseEntity.ok(ApiResponse.success(required))
    }
}
