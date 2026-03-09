package com.qleex.support.dto

data class TicketDetailDto(
    val ticket: SupportTicketDto,
    val replies: List<TicketReplyDto>,
    val booking: TicketBookingSummaryDto?,
)
