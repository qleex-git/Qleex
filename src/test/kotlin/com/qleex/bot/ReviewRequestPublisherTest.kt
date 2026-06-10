package com.qleex.bot

import com.qleex.bookings.entity.Booking
import com.qleex.bookings.enums.BookingStatus
import com.qleex.bookings.repository.BookingRepository
import com.qleex.masters.entity.MasterProfile
import com.qleex.masters.entity.MasterService
import com.qleex.testUser
import com.qleex.users.enums.Role
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.ArgumentCaptor
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.kotlin.any
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import java.time.Instant
import java.util.Optional
import java.util.UUID

@ExtendWith(MockitoExtension::class)
class ReviewRequestPublisherTest {

    private val bookingRepository: BookingRepository = mock()
    private val publisher = ReviewRequestPublisher(bookingRepository)

    private val bookingId = UUID.fromString("00000000-0000-0000-0000-000000000040")
    private val now = Instant.parse("2026-03-22T14:00:00Z")

    private fun setId(entity: Any, id: UUID) {
        val field = entity.javaClass.getDeclaredField("id")
        field.isAccessible = true
        field.set(entity, id)
    }

    private fun booking(): Booking {
        val masterUser = testUser(role = Role.MASTER)
        val master = MasterProfile(user = masterUser, displayName = "M", city = "Moscow", timezone = "UTC")
        val service = MasterService(master = master, name = "Haircut", priceKopecks = 100000, durationMinutes = 60)
        val b = Booking(
            client = testUser(role = Role.CLIENT), master = master, service = service,
            startsAt = now.minusSeconds(3600), endsAt = now, status = BookingStatus.COMPLETED,
            bookingNumber = 1, completedAt = now.minusSeconds(7200),
        )
        setId(b, bookingId)
        return b
    }

    @Test
    fun `markHandled sets review_request_sent_at and saves`() {
        val b = booking()
        assertNull(b.reviewRequestSentAt)
        whenever(bookingRepository.findById(bookingId)).thenReturn(Optional.of(b))

        publisher.markHandled(bookingId, now)

        val captor = ArgumentCaptor.forClass(Booking::class.java)
        verify(bookingRepository).save(captor.capture())
        assertEquals(now, captor.value.reviewRequestSentAt)
    }

    @Test
    fun `markHandled is a no-op when the booking no longer exists`() {
        whenever(bookingRepository.findById(eq(bookingId))).thenReturn(Optional.empty())

        publisher.markHandled(bookingId, now)

        verify(bookingRepository, never()).save(any())
    }
}
