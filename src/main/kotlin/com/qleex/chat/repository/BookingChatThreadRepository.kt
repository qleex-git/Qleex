package com.qleex.chat.repository

import com.qleex.chat.entity.BookingChatThread
import org.springframework.data.jpa.repository.JpaRepository
import java.util.UUID

interface BookingChatThreadRepository : JpaRepository<BookingChatThread, UUID> {
    fun findByBookingId(bookingId: UUID): BookingChatThread?
    fun findAllByBookingIdIn(bookingIds: List<UUID>): List<BookingChatThread>
}
