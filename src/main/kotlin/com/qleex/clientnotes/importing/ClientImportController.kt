package com.qleex.clientnotes.importing

import com.qleex.clientnotes.importing.dto.ImportPreviewDto
import com.qleex.clientnotes.importing.dto.ImportResultDto
import com.qleex.clientnotes.importing.dto.ImportRevertResultDto
import com.qleex.common.exception.BusinessRuleException
import com.qleex.common.response.ApiResponse
import com.qleex.users.entity.User
import org.springframework.http.MediaType
import org.springframework.http.ResponseEntity
import org.springframework.security.access.prepost.PreAuthorize
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController
import org.springframework.web.multipart.MultipartFile
import java.util.UUID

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
     *
     * `consentConfirmed` is the master's 152-ФЗ attestation (see the service KDoc). It defaults to
     * false so an older client that omits the field is rejected rather than silently importing
     * personal data without an attestation on record.
     */
    @PostMapping("/commit", consumes = [MediaType.MULTIPART_FORM_DATA_VALUE])
    fun commit(
        @AuthenticationPrincipal user: User,
        @RequestParam("file") file: MultipartFile,
        @RequestParam("idempotencyKey") idempotencyKey: String,
        @RequestParam(name = "consentConfirmed", defaultValue = "false") consentConfirmed: Boolean,
    ): ResponseEntity<ApiResponse<ImportResultDto>> {
        if (file.isEmpty) throw BusinessRuleException("Файл не выбран")
        return ResponseEntity.ok(
            ApiResponse.success(clientImportService.commit(user, file.bytes, idempotencyKey, consentConfirmed)),
        )
    }

    /**
     * One-shot revert of an import batch — deletes only the clients it created that are still untouched
     * since the import (a booking / note / manual visit / verified login keeps them). Idempotent.
     */
    @PostMapping("/{batchId}/revert")
    fun revert(
        @AuthenticationPrincipal user: User,
        @PathVariable batchId: UUID,
    ): ResponseEntity<ApiResponse<ImportRevertResultDto>> =
        ResponseEntity.ok(ApiResponse.success(clientImportService.revertBatch(user, batchId)))
}
