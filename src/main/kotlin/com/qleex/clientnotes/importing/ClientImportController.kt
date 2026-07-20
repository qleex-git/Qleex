package com.qleex.clientnotes.importing

import com.qleex.clientnotes.importing.dto.ImportInspectDto
import com.qleex.clientnotes.importing.dto.ImportMapping
import com.qleex.clientnotes.importing.dto.ImportOptions
import com.qleex.clientnotes.importing.dto.ImportPreviewDto
import com.qleex.clientnotes.importing.dto.ImportResultDto
import com.qleex.clientnotes.importing.dto.ImportRevertResultDto
import com.qleex.clientnotes.importing.enums.ImportMode
import com.qleex.common.exception.BusinessRuleException
import com.qleex.common.response.ApiResponse
import com.qleex.common.upload.UploadScanGuard
import com.qleex.users.entity.User
import org.springframework.http.HttpHeaders
import org.springframework.http.MediaType
import org.springframework.http.ResponseEntity
import org.springframework.security.access.prepost.PreAuthorize
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController
import org.springframework.web.multipart.MultipartFile
import tools.jackson.databind.ObjectMapper
import java.util.UUID

/**
 * T1.2 — client-base import for masters. The only backend multipart endpoints; photos elsewhere go
 * direct-to-S3. Gated behind `app.clients.import.enabled` (checked in the services).
 *
 * Wizard order: `/template` (optional, when the master has nothing to export) → `/inspect` (read the
 * file's shape, choose sheet / header row / columns) → `/preview` (dry-run, no writes) → `/commit` →
 * `/{batchId}/revert`. `/inspect` and `/preview` write nothing.
 *
 * The `mapping` form field is the master's explicit reading of the file, as JSON. It is optional
 * everywhere: omit it and every parser falls back to its automatic guess.
 */
@RestController
@RequestMapping("/api/v1/app/masters/me/clients/import")
@PreAuthorize("hasRole('MASTER')")
class ClientImportController(
    private val clientImportService: ClientImportService,
    private val clientImportInspector: ClientImportInspector,
    private val importTemplateService: ImportTemplateService,
    private val uploadScanGuard: UploadScanGuard,
    private val objectMapper: ObjectMapper,
) {

    /**
     * Read the uploaded file's shape — sheets, header-row candidates, per-column samples and our
     * automatic guess — so the master can confirm or fix it before anything is parsed for real.
     */
    @PostMapping("/inspect", consumes = [MediaType.MULTIPART_FORM_DATA_VALUE])
    fun inspect(
        @AuthenticationPrincipal user: User,
        @RequestParam("file") file: MultipartFile,
        @RequestParam(name = "mapping", required = false) mapping: String?,
        @RequestParam(name = "options", required = false) options: String?,
    ): ResponseEntity<ApiResponse<ImportInspectDto>> {
        val bytes = scanned(file, user)
        return ResponseEntity.ok(
            ApiResponse.success(
                clientImportInspector.inspect(bytes, parseMapping(mapping), parseOptions(options).mode),
            ),
        )
    }

    @PostMapping("/preview", consumes = [MediaType.MULTIPART_FORM_DATA_VALUE])
    fun preview(
        @AuthenticationPrincipal user: User,
        @RequestParam("file") file: MultipartFile,
        @RequestParam(name = "mapping", required = false) mapping: String?,
        @RequestParam(name = "options", required = false) options: String?,
    ): ResponseEntity<ApiResponse<ImportPreviewDto>> {
        val bytes = scanned(file, user)
        // The preview needs the options too: VISITS mode classifies rows completely differently, so a
        // preview computed in the wrong mode would show the master an outcome the commit won't produce.
        return ResponseEntity.ok(
            ApiResponse.success(
                clientImportService.preview(user, bytes, parseMapping(mapping), parseOptions(options)),
            ),
        )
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
        @RequestParam(name = "mapping", required = false) mapping: String?,
        @RequestParam(name = "options", required = false) options: String?,
    ): ResponseEntity<ApiResponse<ImportResultDto>> {
        val bytes = scanned(file, user)
        return ResponseEntity.ok(
            ApiResponse.success(
                clientImportService.commit(
                    user, bytes, idempotencyKey, consentConfirmed,
                    parseMapping(mapping), parseOptions(options),
                ),
            ),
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

    /**
     * Blank template for masters with nothing to export (a phone book, a paper notebook, or a vendor
     * that only releases data through support). Not `ApiResponse`-wrapped — it's a file download.
     */
    @GetMapping("/template")
    fun template(
        @AuthenticationPrincipal user: User,
        @RequestParam(name = "format", defaultValue = "xlsx") format: String,
        @RequestParam(name = "mode", defaultValue = "CLIENTS") mode: ImportMode,
    ): ResponseEntity<ByteArray> {
        val xlsx = when (format.lowercase()) {
            "xlsx" -> true
            "csv" -> false
            else -> throw BusinessRuleException("Неизвестный формат шаблона")
        }
        val body = if (xlsx) importTemplateService.xlsx(mode) else importTemplateService.csv(mode)
        val filename =
            if (xlsx) ImportTemplateService.xlsxFilename(mode) else ImportTemplateService.csvFilename(mode)
        val contentType = if (xlsx) XLSX_MEDIA_TYPE else "text/csv; charset=UTF-8"

        return ResponseEntity.ok()
            .header(HttpHeaders.CONTENT_TYPE, contentType)
            .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"$filename\"")
            .header(HttpHeaders.CACHE_CONTROL, "no-store, private")
            .body(body)
    }

    /**
     * The mapping arrives as a JSON string in a multipart field (the body itself is the file). A
     * malformed value is the caller's error, so it becomes a 409 business error rather than a 500.
     */
    /**
     * Reads the upload once and puts it through the scanner before ANY parser sees it (G13).
     *
     * `file.bytes` is re-read on every access, so taking it once here also stops the same upload being
     * materialised twice per request. With no scanner configured this is a no-op — see [UploadScanGuard].
     */
    private fun scanned(file: MultipartFile, user: User): ByteArray {
        if (file.isEmpty) throw BusinessRuleException("Файл не выбран")
        val bytes = file.bytes
        uploadScanGuard.require(bytes, CLIENT_IMPORT_CONTEXT, user.id)
        return bytes
    }

    private fun parseMapping(raw: String?): ImportMapping? {
        val json = raw?.takeIf { it.isNotBlank() } ?: return null
        val mapping = try {
            objectMapper.readValue(json, ImportMapping::class.java)
        } catch (_: Exception) {
            throw BusinessRuleException("Некорректное сопоставление колонок")
        }
        if (mapping.sheetIndex != null && mapping.sheetIndex !in 0..ImportMapping.MAX_SHEET_INDEX) {
            throw BusinessRuleException("Некорректный лист")
        }
        if (mapping.headerRow != null && mapping.headerRow !in 0..ImportMapping.MAX_HEADER_ROW) {
            throw BusinessRuleException("Некорректная строка заголовка")
        }
        if (mapping.columns != null && mapping.columns.keys.any { it < 0 || it >= CsvClientParser.MAX_COLS }) {
            throw BusinessRuleException("Некорректный номер колонки")
        }
        return mapping
    }

    /** Write-side switches (create tags / update existing / overwrite), also a JSON multipart field. */
    private fun parseOptions(raw: String?): ImportOptions {
        val json = raw?.takeIf { it.isNotBlank() } ?: return ImportOptions.DEFAULT
        return try {
            objectMapper.readValue(json, ImportOptions::class.java)
        } catch (_: Exception) {
            throw BusinessRuleException("Некорректные параметры импорта")
        }
    }

    private companion object {
        const val XLSX_MEDIA_TYPE = "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"
        const val CLIENT_IMPORT_CONTEXT = "client-import"
    }
}
