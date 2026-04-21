package com.qleex.admin

import com.qleex.bookings.dto.BookingDto
import com.qleex.bookings.enums.BookingStatus
import com.qleex.bookings.repository.BookingRepository
import org.springframework.data.domain.PageRequest
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Clock
import java.time.Instant
import java.util.UUID

@Service
class AdminBookingQueryService(
    private val bookingRepository: BookingRepository,
    private val clock: Clock,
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
        val now = Instant.now(clock)
        return bookingRepository
            .findAllFiltered(status, clientId, masterId, from, to, PageRequest.of(page, size))
            .map { BookingDto.from(it, now = now) }
            .toList()
    }
}
