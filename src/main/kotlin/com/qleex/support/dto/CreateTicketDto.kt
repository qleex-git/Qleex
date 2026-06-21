package com.qleex.support.dto

import com.qleex.support.enums.TicketCategory
import com.qleex.support.enums.TicketSeverity
import com.qleex.support.enums.TicketSource
import com.qleex.support.enums.TicketType
import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.Size
import java.util.UUID

data class CreateTicketDto(
    val type: TicketType,
    val category: TicketCategory? = null,
    val severity: TicketSeverity? = null,
    val source: TicketSource? = null,
    val bookingId: UUID? = null,
    // Pair-chat complaint target when there is no booking. Normally populated by
    // ChatService.reportMessageByThread; even if a client supplies it directly, createTicket
    // verifies the author is a participant of that thread before linking, so it can't target
    // an arbitrary thread.
    val threadId: UUID? = null,
    @field:NotBlank @field:Size(max = 5000) val message: String,
    @field:Size(max = 200) val subject: String? = null,
) {
    val effectiveCategory: TicketCategory get() = category ?: TicketCategory.OTHER
    val effectiveSeverity: TicketSeverity get() = severity ?: TicketSeverity.STANDARD
    val effectiveSource: TicketSource get() = source ?: TicketSource.DIRECT
}
