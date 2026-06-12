package com.qleex.support

import com.qleex.admin.dto.AdminUserDto
import com.qleex.admin.dto.AdminUserDtoAssembler
import com.qleex.bookings.dto.BookingDto
import com.qleex.bookings.repository.BookingRepository
import com.qleex.common.response.ApiResponse
import com.qleex.support.dto.AssignTicketDto
import com.qleex.support.dto.CreateReplyDto
import com.qleex.support.dto.SupportTicketDto
import com.qleex.support.dto.TicketDetailDto
import com.qleex.support.dto.TicketReplyDto
import com.qleex.support.dto.UpdateTicketStatusDto
import com.qleex.support.enums.TicketStatus
import com.qleex.support.enums.TicketType
import com.qleex.users.entity.User
import com.qleex.users.repository.UserAuthIdentityRepository
import com.qleex.users.repository.UserRepository
import jakarta.validation.Valid
import org.springframework.data.domain.PageRequest
import org.springframework.data.domain.Sort
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.security.access.prepost.PreAuthorize
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PatchMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController
import java.time.Clock
import java.time.Instant
import java.util.UUID

@RestController
@RequestMapping("/api/v1/support")
class SupportController(
    private val bookingRepository: BookingRepository,
    private val userRepository: UserRepository,
    private val identityRepository: UserAuthIdentityRepository,
    private val assembler: AdminUserDtoAssembler,
    private val supportTicketService: SupportTicketService,
    private val supportSalonService: SupportSalonService,
    private val adminAuditService: com.qleex.audit.AdminAuditService,
    private val clock: Clock,
) {

    @GetMapping("/bookings")
    @PreAuthorize("hasAuthority('PERM_VIEW_BOOKINGS_ADMIN')")
    fun listBookings(
        @RequestParam(defaultValue = "0") page: Int,
        @RequestParam(defaultValue = "50") size: Int,
    ): ResponseEntity<ApiResponse<List<BookingDto>>> {
        if (page < 0 || size <= 0) return ResponseEntity.badRequest()
            .body(ApiResponse.error("page must be >= 0, size must be >= 1"))
        val cappedSize = size.coerceAtMost(100)
        val now = Instant.now(clock)
        val bookings = bookingRepository
            .findAll(PageRequest.of(page, cappedSize, Sort.by(Sort.Direction.DESC, "createdAt")))
            .map { BookingDto.from(it, now = now) }
            .toList()
        return ResponseEntity.ok(ApiResponse.success(bookings))
    }

    @GetMapping("/users")
    @PreAuthorize("hasAuthority('PERM_VIEW_USERS')")
    fun searchUsers(
        @RequestParam(required = false) q: String?,
        @RequestParam(defaultValue = "0") page: Int,
        @RequestParam(defaultValue = "50") size: Int,
    ): ResponseEntity<ApiResponse<List<AdminUserDto>>> {
        if (page < 0 || size <= 0) return ResponseEntity.badRequest()
            .body(ApiResponse.error("page must be >= 0, size must be >= 1"))
        val cappedSize = size.coerceAtMost(100)

        val dtos = if (q.isNullOrBlank()) {
            val usersPage = userRepository.findAll(
                PageRequest.of(page, cappedSize, Sort.by(Sort.Direction.DESC, "createdAt")),
            )
            assembler.assemble(usersPage.content)
        } else {
            val identities = identityRepository
                .findTop200ByProviderUserIdContainingIgnoreCaseOrderByCreatedAtDesc(q)
            val distinctUsers = identities.map { it.user }.distinctBy { it.id }
            assembler.assemble(distinctUsers)
        }
        return ResponseEntity.ok(ApiResponse.success(dtos))
    }

    @GetMapping("/tickets")
    @PreAuthorize("hasAuthority('PERM_VIEW_TICKETS')")
    fun listTickets(
        @RequestParam(required = false) status: TicketStatus?,
        @RequestParam(required = false) type: TicketType?,
        @RequestParam(required = false) authorId: UUID?,
        @RequestParam(required = false) bookingId: UUID?,
        @RequestParam(defaultValue = "0") page: Int,
        @RequestParam(defaultValue = "50") size: Int,
    ): ResponseEntity<ApiResponse<List<SupportTicketDto>>> {
        if (page < 0 || size <= 0) return ResponseEntity.badRequest()
            .body(ApiResponse.error("page must be >= 0, size must be >= 1"))
        val cappedSize = size.coerceAtMost(100)
        return ResponseEntity.ok(ApiResponse.success(supportTicketService.listAllTickets(status, type, authorId, bookingId, page, cappedSize)))
    }

    @GetMapping("/tickets/{id}")
    @PreAuthorize("hasAuthority('PERM_VIEW_TICKETS')")
    fun getTicketDetail(
        @AuthenticationPrincipal user: User,
        @PathVariable id: UUID,
        request: jakarta.servlet.http.HttpServletRequest,
    ): ResponseEntity<ApiResponse<TicketDetailDto>> {
        val detail = supportTicketService.getTicketDetail(user, id)
        // 152-ФЗ: a ticket thread is PII — record who read it (throttled, fail-open).
        adminAuditService.logSensitiveRead(
            action = "VIEW_SUPPORT_TICKET", actor = user, request = request,
            entityType = "TICKET", entityId = id.toString(),
        )
        return ResponseEntity.ok(ApiResponse.success(detail))
    }

    @PostMapping("/tickets/{id}/replies")
    @PreAuthorize("hasAuthority('PERM_REPLY_TICKET')")
    fun addTicketReply(
        @AuthenticationPrincipal user: User,
        @PathVariable id: UUID,
        @Valid @RequestBody dto: CreateReplyDto,
    ): ResponseEntity<ApiResponse<TicketReplyDto>> =
        ResponseEntity.status(HttpStatus.CREATED)
            .body(ApiResponse.success(supportTicketService.addReply(user, id, dto)))

    @PostMapping("/tickets/{id}/assign")
    @PreAuthorize("hasAuthority('PERM_CHANGE_TICKET_STATUS')")
    fun assignTicket(
        @AuthenticationPrincipal user: User,
        @PathVariable id: UUID,
        @Valid @RequestBody body: AssignTicketDto,
    ): ResponseEntity<ApiResponse<SupportTicketDto>> =
        ResponseEntity.ok(ApiResponse.success(supportTicketService.assignTicket(user, id, body.assigneeId)))

    @PatchMapping("/tickets/{id}/status")
    @PreAuthorize("hasAuthority('PERM_CHANGE_TICKET_STATUS')")
    fun changeTicketStatus(
        @AuthenticationPrincipal user: User,
        @PathVariable id: UUID,
        @Valid @RequestBody dto: UpdateTicketStatusDto,
    ): ResponseEntity<ApiResponse<SupportTicketDto>> =
        ResponseEntity.ok(ApiResponse.success(supportTicketService.changeStatus(user, id, dto.status)))

    // ── Salon support ───────────────────────────────────────────────────────────
    //
    // F38: replaced repurposed PERM_VIEW_BOOKINGS_ADMIN with semantic
    // PERM_VIEW_SALONS_ADMIN (read-only salon access). SUPPORT carries it
    // for ticket triage; ADMIN/SUPER_ADMIN have it alongside MANAGE_SALONS.

    @GetMapping("/salons/{salonId}")
    @PreAuthorize("hasAuthority('PERM_VIEW_SALONS_ADMIN')")
    fun getSalonDetail(
        @PathVariable salonId: UUID,
    ): ResponseEntity<ApiResponse<SupportSalonDetailDto>> =
        ResponseEntity.ok(ApiResponse.success(supportSalonService.getSalonDetail(salonId)))

    @GetMapping("/salons/{salonId}/team-chat")
    @PreAuthorize("hasAuthority('PERM_VIEW_SALONS_ADMIN')")
    fun getSalonTeamChat(
        @PathVariable salonId: UUID,
        @RequestParam(defaultValue = "0") page: Int,
        @RequestParam(defaultValue = "50") size: Int,
    ): ResponseEntity<ApiResponse<List<com.qleex.salons.teamchat.TeamChatMessageDto>>> {
        if (page < 0 || size <= 0) return ResponseEntity.badRequest()
            .body(ApiResponse.error("page must be >= 0, size must be >= 1"))
        val cappedSize = size.coerceAtMost(100)
        return ResponseEntity.ok(ApiResponse.success(supportSalonService.getTeamChat(salonId, page, cappedSize)))
    }
}
