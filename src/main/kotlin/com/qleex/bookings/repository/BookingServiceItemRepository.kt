package com.qleex.bookings.repository

import com.qleex.bookings.entity.BookingServiceItem
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import java.util.UUID

interface BookingServiceItemRepository : JpaRepository<BookingServiceItem, UUID> {
    fun findAllByBookingIdOrderBySortOrder(bookingId: UUID): List<BookingServiceItem>

    @Query("SELECT i FROM BookingServiceItem i WHERE i.booking.id IN :bookingIds ORDER BY i.booking.id, i.sortOrder")
    fun findAllByBookingIdInOrderBySortOrder(@Param("bookingIds") bookingIds: Collection<UUID>): List<BookingServiceItem>
}
