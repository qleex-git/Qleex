package com.qleex.admin

import com.qleex.bookings.dto.BookingDto
import com.qleex.bookings.enums.BookingStatus
import com.qleex.bookings.repository.BookingRepository
import org.springframework.data.domain.PageRequest
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Instant
import java.util.UUID

@Service
class AdminBookingQueryService(
    private val bookingRepository: BookingRepository,
) {

    @Transactional(readOnly = true)
    fun listBookings(
        status: BookingStatus?,
        clientId: UUID?,
        masterId: UUID?,
        from: Instant?,
        to: Instant?,
        page: Int,
        size: Int,
    ): List<BookingDto> {
        return bookingRepository
            .findAllFiltered(status, clientId, masterId, from, to, PageRequest.of(page, size))
            .map { BookingDto.from(it) }
            .toList()
    }
}
