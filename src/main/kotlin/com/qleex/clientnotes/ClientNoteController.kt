package com.qleex.clientnotes

import com.qleex.clientnotes.dto.BirthdayDto
import com.qleex.clientnotes.dto.ClientNoteDto
import com.qleex.clientnotes.dto.ClientVisitDto
import com.qleex.clientnotes.dto.MasterClientDto
import com.qleex.clientnotes.dto.UpsertClientNoteDto
import com.qleex.clientnotes.enums.ClientSegment
import com.qleex.clientnotes.enums.ClientSort
import com.qleex.common.response.ApiResponse
import com.qleex.common.response.PaginationDefaults
import com.qleex.users.entity.User
import jakarta.validation.Valid
import org.springframework.data.domain.Page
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
import java.util.UUID

@RestController
@RequestMapping("/api/v1/app/masters/me")
@PreAuthorize("hasRole('MASTER')")
class ClientNoteController(
    private val clientNoteService: ClientNoteService,
    private val clientContactService: ClientContactService,
    private val clientMergeService: ClientMergeService,
    private val pastVisitService: com.qleex.clientnotes.importing.PastVisitService,
    private val clientExportService: ClientExportService,
    private val reAuthService: com.qleex.auth.ReAuthService,
    private val clientLookupService: ClientLookupService,
    private val clientBlockService: ClientBlockService,
    private val chatService: com.qleex.chat.ChatService,
    private val clock: java.time.Clock,
) {
    /** Walk-in dup-detection: is this phone already one of my clients? Null if not (scoped). */
    @GetMapping("/clients/lookup")
    fun lookupClientByPhone(
        @AuthenticationPrincipal user: User,
        @RequestParam phone: String,
    ): ResponseEntity<ApiResponse<com.qleex.clientnotes.dto.ClientLookupDto?>> =
        ResponseEntity.ok(ApiResponse.success(clientLookupService.lookupByPhone(user, phone)))

    /** feature #1 «Депозит по риску» — lazy no-show reliability signal for the CRM client card. Null
     *  (→ no badge) when the deposit-risk feature is off or the client isn't one of this master's. */
    @GetMapping("/clients/{clientId}/reliability")
    fun getClientReliability(
        @AuthenticationPrincipal user: User,
        @PathVariable clientId: UUID,
    ): ResponseEntity<ApiResponse<com.qleex.clientnotes.dto.ClientReliabilityDto?>> =
        ResponseEntity.ok(ApiResponse.success(clientLookupService.getClientReliability(user, clientId)))

    /** «Чёрный список»: clients this master has blocked from online self-booking. */
    @GetMapping("/clients/blocked")
    fun listBlockedClients(
        @AuthenticationPrincipal user: User,
    ): ResponseEntity<ApiResponse<List<com.qleex.clientnotes.dto.BlockedClientDto>>> =
        ResponseEntity.ok(ApiResponse.success(clientBlockService.listBlocked(user)))

    /** Block a client (must be one of this master's clients). Idempotent — re-block updates the reason. */
    @PostMapping("/clients/{clientId}/block")
    fun blockClient(
        @AuthenticationPrincipal user: User,
        @PathVariable clientId: UUID,
        @Valid @RequestBody dto: com.qleex.clientnotes.dto.BlockClientDto,
    ): ResponseEntity<ApiResponse<com.qleex.clientnotes.dto.BlockedClientDto>> =
        ResponseEntity.ok(ApiResponse.success(clientBlockService.block(user, clientId, dto.reason)))

    /** Unblock a client. No-op if they were not blocked. */
    @DeleteMapping("/clients/{clientId}/block")
    fun unblockClient(
        @AuthenticationPrincipal user: User,
        @PathVariable clientId: UUID,
    ): ResponseEntity<ApiResponse<Unit>> {
        clientBlockService.unblock(user, clientId)
        return ResponseEntity.ok(ApiResponse.success(Unit))
    }

    /** Pair-chat: master opens (or continues) a direct chat with an existing client (C1 «Написать»).
     *  Returns { threadId, message } → the FE switches from clientId- to threadId-addressing. */
    @PostMapping("/clients/{clientId}/chat")
    fun openClientChat(
        @AuthenticationPrincipal user: User,
        @PathVariable clientId: UUID,
        @Valid @RequestBody dto: com.qleex.chat.dto.SendChatMessageDto,
    ): ResponseEntity<ApiResponse<com.qleex.chat.dto.OpenDirectChatResultDto>> =
        ResponseEntity.ok(ApiResponse.success(chatService.sendDirectMessage(user, clientId, dto)))

    @PutMapping("/client-notes/{clientId}")
    fun upsertNote(
        @AuthenticationPrincipal user: User,
        @PathVariable clientId: UUID,
        @Valid @RequestBody dto: UpsertClientNoteDto,
    ): ResponseEntity<ApiResponse<ClientNoteDto>> =
        ResponseEntity.ok(ApiResponse.success(clientNoteService.upsertNote(user, clientId, dto)))

    @GetMapping("/client-notes/{clientId}")
    fun getClientCard(
        @AuthenticationPrincipal user: User,
        @PathVariable clientId: UUID,
    ): ResponseEntity<ApiResponse<ClientNoteDto?>> =
        ResponseEntity.ok(ApiResponse.success(clientNoteService.getClientCard(user, clientId)))

    @GetMapping("/client-notes")
    fun getAllNotes(
        @AuthenticationPrincipal user: User,
    ): ResponseEntity<ApiResponse<List<ClientNoteDto>>> =
        ResponseEntity.ok(ApiResponse.success(clientNoteService.getAllNotes(user)))

    @DeleteMapping("/client-notes/{clientId}")
    fun deleteNote(
        @AuthenticationPrincipal user: User,
        @PathVariable clientId: UUID,
    ): ResponseEntity<ApiResponse<Nothing?>> {
        clientNoteService.deleteNote(user, clientId)
        return ResponseEntity.ok(ApiResponse(success = true, data = null, message = "Note deleted"))
    }

    @GetMapping("/clients")
    fun getClients(
        @AuthenticationPrincipal user: User,
        @RequestParam(required = false) tagId: UUID?,
        @RequestParam(required = false) q: String?,
        @RequestParam(required = false) segment: ClientSegment?,
        @RequestParam(defaultValue = "LAST_VISIT_DESC") sort: ClientSort,
        @RequestParam(defaultValue = "0") page: Int,
        @RequestParam(defaultValue = "20") size: Int,
    ): ResponseEntity<ApiResponse<Page<MasterClientDto>>> {
        // Clamp pagination so a negative page can't 500 (PageRequest.of throws) and an unbounded
        // size can't pull the whole client base (the SQL fragment passes size to maxResults raw).
        val clampedPage = page.coerceAtLeast(0)
        val clampedSize = size.coerceIn(1, PaginationDefaults.MAX_PAGE_SIZE)
        return ResponseEntity.ok(ApiResponse.success(clientNoteService.getClientList(user, tagId, q, segment, sort, clampedPage, clampedSize)))
    }

    // T1.1 — promote a STUB client by adding a phone. 409 CLIENT_PHONE_TAKEN (details.existingClientId)
    // when the phone already belongs to another client → the FE offers an explicit merge.
    @PutMapping("/clients/{id}/contact")
    fun addClientContact(
        @AuthenticationPrincipal user: User,
        @PathVariable id: UUID,
        @Valid @RequestBody dto: com.qleex.clientnotes.dto.AddClientContactDto,
    ): ResponseEntity<ApiResponse<Map<String, String>>> {
        clientContactService.addPhone(user, id, dto.phone)
        return ResponseEntity.ok(ApiResponse.success(mapOf("clientId" to id.toString())))
    }

    // T1.1 — merge a master's STUB client into one of their existing clients (explicit, after the
    // promotion bridge surfaced a phone collision). Repoints all client_id rows + tombstones the stub.
    @PostMapping("/clients/{stubId}/merge-into/{survivorId}")
    fun mergeClient(
        @AuthenticationPrincipal user: User,
        @PathVariable stubId: UUID,
        @PathVariable survivorId: UUID,
    ): ResponseEntity<ApiResponse<Map<String, String>>> {
        clientMergeService.merge(user, stubId, survivorId)
        return ResponseEntity.ok(ApiResponse.success(mapOf("survivorId" to survivorId.toString())))
    }

    // T1.2 — manually record a client's past visit (digitize the paper book) → imported_visit(MANUAL).
    @PostMapping("/clients/{clientId}/visits")
    fun addPastVisit(
        @AuthenticationPrincipal user: User,
        @PathVariable clientId: UUID,
        @Valid @RequestBody dto: com.qleex.clientnotes.importing.dto.AddPastVisitDto,
    ): ResponseEntity<ApiResponse<Map<String, String>>> {
        val visit = pastVisitService.addPastVisit(user, clientId, dto)
        return ResponseEntity.ok(ApiResponse.success(mapOf("visitId" to requireNotNull(visit.id).toString())))
    }

    @GetMapping("/clients/birthdays")
    fun getBirthdays(
        @AuthenticationPrincipal user: User,
        @RequestParam(defaultValue = "7") days: Int,
    ): ResponseEntity<ApiResponse<List<BirthdayDto>>> =
        // Cap the window: getUpcomingBirthdays loads all of this master's notes in-memory, so an
        // unbounded `days` would be a heap-pressure vector.
        ResponseEntity.ok(ApiResponse.success(clientNoteService.getUpcomingBirthdays(user, days.coerceIn(0, 365))))

    @GetMapping("/clients/{clientId}/visits")
    fun getClientVisits(
        @AuthenticationPrincipal user: User,
        @PathVariable clientId: UUID,
    ): ResponseEntity<ApiResponse<List<ClientVisitDto>>> =
        ResponseEntity.ok(ApiResponse.success(clientNoteService.getClientVisits(user, clientId)))

    @GetMapping("/clients/export", produces = ["text/csv"])
    fun exportClients(@AuthenticationPrincipal user: User): ResponseEntity<ByteArray> {
        val csv = clientExportService.export(user)
        val date = java.time.LocalDate.now(clock)
        return ResponseEntity.ok()
            .header("Content-Type", "text/csv; charset=UTF-8")
            .header("Content-Disposition", "attachment; filename=\"clients_$date.csv\"")
            .header("Cache-Control", "no-store, private")
            .body(csv)
    }

    // T1.2 — FULL UNMASKED export of the master's own base ("no lock-in"). Sensitive bulk PII → gated
    // behind a step-up re-auth (consumes a fresh-OTP marker), then rate-limited + audited in the service.
    @GetMapping("/clients/export/full")
    fun exportClientsFull(
        @AuthenticationPrincipal user: User,
        request: jakarta.servlet.http.HttpServletRequest,
        @RequestParam(name = "format", defaultValue = "csv") format: String,
    ): ResponseEntity<ByteArray> {
        reAuthService.requireStepUpFromRequest(request, requireNotNull(user.id))
        val date = java.time.LocalDate.now(clock)
        val xlsx = when (format.lowercase()) {
            "xlsx" -> true
            "csv" -> false
            else -> throw com.qleex.common.exception.BusinessRuleException("Неизвестный формат экспорта")
        }
        // The xlsx variant also carries the visit history on its own sheet — see the service KDoc.
        val body = if (xlsx) clientExportService.exportFullXlsx(user) else clientExportService.exportFull(user)
        return ResponseEntity.ok()
            .header(
                "Content-Type",
                if (xlsx) "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet" else "text/csv; charset=UTF-8",
            )
            .header(
                "Content-Disposition",
                "attachment; filename=\"clients_full_$date.${if (xlsx) "xlsx" else "csv"}\"",
            )
            .header("Cache-Control", "no-store, private")
            .body(body)
    }
}
