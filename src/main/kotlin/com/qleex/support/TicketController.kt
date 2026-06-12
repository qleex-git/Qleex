package com.qleex.support

import com.qleex.common.response.ApiResponse
import com.qleex.support.dto.CreateReplyDto
import com.qleex.support.dto.CreateTicketDto
import com.qleex.support.dto.SupportTicketDto
import com.qleex.support.dto.TicketDetailDto
import com.qleex.support.dto.TicketReplyDto
import com.qleex.support.enums.TicketStatus
import com.qleex.users.entity.User
import jakarta.validation.Valid
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController
import java.util.UUID

@RestController
@RequestMapping("/api/v1/app/tickets")
class TicketController(
    private val supportTicketService: SupportTicketService,
) {

    @PostMapping
    fun createTicket(
        @AuthenticationPrincipal user: User,
        @Valid @RequestBody dto: CreateTicketDto,
    ): ResponseEntity<ApiResponse<TicketDetailDto>> =
        ResponseEntity.status(HttpStatus.CREATED)
            .body(ApiResponse.success(supportTicketService.createTicket(user, dto)))

    @GetMapping
    fun listMyTickets(
        @AuthenticationPrincipal user: User,
        @RequestParam(required = false) status: TicketStatus?,
        @RequestParam(defaultValue = "0") page: Int,
        @RequestParam(defaultValue = "20") size: Int,
    ): ResponseEntity<ApiResponse<List<SupportTicketDto>>> =
        ResponseEntity.ok(ApiResponse.success(supportTicketService.listMyTickets(user, status, page, size)))

    @GetMapping("/{id}")
    fun getTicketDetail(
        @AuthenticationPrincipal user: User,
        @PathVariable id: UUID,
    ): ResponseEntity<ApiResponse<TicketDetailDto>> =
        ResponseEntity.ok(ApiResponse.success(supportTicketService.getTicketDetail(user, id)))

    @PostMapping("/{id}/replies")
    fun addReply(
        @AuthenticationPrincipal user: User,
        @PathVariable id: UUID,
        @Valid @RequestBody dto: CreateReplyDto,
    ): ResponseEntity<ApiResponse<TicketReplyDto>> =
        ResponseEntity.status(HttpStatus.CREATED)
            .body(ApiResponse.success(supportTicketService.addReply(user, id, dto)))

    @PostMapping("/{id}/rating")
    fun rateTicket(
        @AuthenticationPrincipal user: User,
        @PathVariable id: UUID,
        @Valid @RequestBody dto: com.qleex.support.dto.RateTicketDto,
    ): ResponseEntity<ApiResponse<Unit>> {
        supportTicketService.rateTicket(user, id, dto)
        return ResponseEntity.ok(ApiResponse.success(Unit))
    }
}
