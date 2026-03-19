package com.qleex.clientnotes

import com.qleex.clientnotes.dto.ClientNoteDto
import com.qleex.clientnotes.dto.UpsertClientNoteDto
import com.qleex.common.response.ApiResponse
import com.qleex.users.entity.User
import jakarta.validation.Valid
import org.springframework.http.ResponseEntity
import org.springframework.security.access.prepost.PreAuthorize
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.web.bind.annotation.*
import java.util.UUID

@RestController
@RequestMapping("/api/v1/app/masters/me/client-notes")
@PreAuthorize("hasRole('MASTER')")
class ClientNoteController(
    private val clientNoteService: ClientNoteService,
) {
    @PutMapping("/{clientId}")
    fun upsertNote(
        @AuthenticationPrincipal user: User,
        @PathVariable clientId: UUID,
        @Valid @RequestBody dto: UpsertClientNoteDto,
    ): ResponseEntity<ApiResponse<ClientNoteDto>> =
        ResponseEntity.ok(ApiResponse.success(clientNoteService.upsertNote(user, clientId, dto)))

    @GetMapping("/{clientId}")
    fun getClientCard(
        @AuthenticationPrincipal user: User,
        @PathVariable clientId: UUID,
    ): ResponseEntity<ApiResponse<ClientNoteDto?>> =
        ResponseEntity.ok(ApiResponse.success(clientNoteService.getClientCard(user, clientId)))

    @GetMapping
    fun getAllNotes(
        @AuthenticationPrincipal user: User,
    ): ResponseEntity<ApiResponse<List<ClientNoteDto>>> =
        ResponseEntity.ok(ApiResponse.success(clientNoteService.getAllNotes(user)))

    @DeleteMapping("/{clientId}")
    fun deleteNote(
        @AuthenticationPrincipal user: User,
        @PathVariable clientId: UUID,
    ): ResponseEntity<ApiResponse<Nothing?>> {
        clientNoteService.deleteNote(user, clientId)
        return ResponseEntity.ok(ApiResponse(success = true, data = null, message = "Note deleted"))
    }
}
