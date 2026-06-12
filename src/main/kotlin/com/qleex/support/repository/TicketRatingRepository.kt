package com.qleex.support.repository

import com.qleex.support.entity.TicketRating
import org.springframework.data.jpa.repository.JpaRepository
import java.util.UUID

interface TicketRatingRepository : JpaRepository<TicketRating, UUID> {
    fun existsByTicketId(ticketId: UUID): Boolean
}
