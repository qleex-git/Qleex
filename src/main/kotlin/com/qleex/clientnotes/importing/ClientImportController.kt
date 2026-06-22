package com.qleex.clientnotes.importing

import com.qleex.clientnotes.importing.dto.ImportPreviewDto
import com.qleex.clientnotes.importing.dto.ImportResultDto
import com.qleex.common.exception.BusinessRuleException
import com.qleex.common.response.ApiResponse
import com.qleex.users.entity.User
import org.springframework.http.MediaType
import org.springframework.http.ResponseEntity
import org.springframework.security.access.prepost.PreAuthorize
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController
import org.springframework.web.multipart.MultipartFile

/**
 * T1.2 — client-base import for masters. First (and currently only) backend multipart endpoint;
 * photos elsewhere go direct-to-S3. Gated behind `app.clients.import.enabled` (checked in the
 * service). The preview is a dry-run — no data is written.
 */
@RestController
@RequestMapping("/api/v1/app/masters/me/clients/import")
@PreAuthorize("hasRole('MASTER')")
class ClientImportController(
    private val clientImportService: ClientImportService,
) {

    @PostMapping("/preview", consumes = [MediaType.MULTIPART_FORM_DATA_VALUE])
    fun preview(
        @AuthenticationPrincipal user: User,
        @RequestParam("file") file: MultipartFile,
    ): ResponseEntity<ApiResponse<ImportPreviewDto>> {
        if (file.isEmpty) throw BusinessRuleException("Файл не выбран")
        return ResponseEntity.ok(ApiResponse.success(clientImportService.preview(user, file.bytes)))
    }

    /**
     * Commit the import — creates clients under an import_batch. `idempotencyKey` (a per-attempt UUID
     * from the client) makes a double-submit a no-op (rejected), which matters because name-only stubs
     * have no phone to dedup. Dry-run [preview] first.
     */
    @PostMapping("/commit", consumes = [MediaType.MULTIPART_FORM_DATA_VALUE])
    fun commit(
        @AuthenticationPrincipal user: User,
        @RequestParam("file") file: MultipartFile,
        @RequestParam("idempotencyKey") idempotencyKey: String,
    ): ResponseEntity<ApiResponse<ImportResultDto>> {
        if (file.isEmpty) throw BusinessRuleException("Файл не выбран")
        return ResponseEntity.ok(ApiResponse.success(clientImportService.commit(user, file.bytes, idempotencyKey)))
    }
}
