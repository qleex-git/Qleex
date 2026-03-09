package com.qleex.reviews

import com.qleex.bookings.entity.Booking
import com.qleex.bookings.enums.BookingStatus
import com.qleex.bookings.repository.BookingRepository
import com.qleex.common.exception.BusinessRuleException
import com.qleex.common.exception.NotFoundException
import com.qleex.common.outbox.DomainEvent
import com.qleex.common.outbox.OutboxService
import com.qleex.masters.entity.MasterProfile
import com.qleex.masters.entity.MasterService
import com.qleex.reviews.dto.CreateReviewDto
import com.qleex.reviews.entity.Review
import com.qleex.reviews.repository.ReviewRepository
import com.qleex.testUser
import com.qleex.users.enums.Role
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.kotlin.*
import java.time.Instant
import java.util.*

@ExtendWith(MockitoExtension::class)
class ReviewServiceTest {

    @Mock lateinit var reviewRepository: ReviewRepository
    @Mock lateinit var bookingRepository: BookingRepository
    @Mock lateinit var outboxService: OutboxService

    private lateinit var reviewService: ReviewService

    private val clientId = UUID.fromString("00000000-0000-0000-0000-000000000001")
    private val masterUserId = UUID.fromString("00000000-0000-0000-0000-000000000002")
    private val masterId = UUID.fromString("00000000-0000-0000-0000-000000000010")
    private val serviceId = UUID.fromString("00000000-0000-0000-0000-000000000020")
    private val bookingId = UUID.fromString("00000000-0000-0000-0000-000000000040")
    private val reviewId = UUID.fromString("00000000-0000-0000-0000-000000000050")

    private fun setId(entity: Any, id: UUID) {
        val field = entity.javaClass.getDeclaredField("id")
        field.isAccessible = true
        field.set(entity, id)
    }

    private val clientUser = testUser(id = clientId, role = Role.CLIENT, name = "Test Client")
    private val masterUser = testUser(id = masterUserId, role = Role.MASTER)

    private fun testMasterProfile(): MasterProfile {
        val profile = MasterProfile(user = masterUser, displayName = "Master", city = "Moscow")
        setId(profile, masterId)
        return profile
    }

    private fun testMasterService(master: MasterProfile = testMasterProfile()): MasterService {
        val ms = MasterService(master = master, name = "Haircut", priceKopecks = 200000, durationMinutes = 60)
        setId(ms, serviceId)
        return ms
    }

    private fun testBooking(
        status: BookingStatus = BookingStatus.COMPLETED,
        master: MasterProfile = testMasterProfile(),
        service: MasterService = testMasterService(master),
    ): Booking {
        val booking = Booking(
            client = clientUser,
            master = master,
            service = service,
            startsAt = Instant.parse("2025-06-01T10:00:00Z"),
            endsAt = Instant.parse("2025-06-01T11:00:00Z"),
            status = status,
        )
        setId(booking, bookingId)
        return booking
    }

    @BeforeEach
    fun setUp() {
        reviewService = ReviewService(reviewRepository, bookingRepository, outboxService)
    }

    // --- createReview ---

    @Test
    fun `createReview succeeds for completed booking`() {
        val master = testMasterProfile()
        val booking = testBooking(BookingStatus.COMPLETED, master)
        val dto = CreateReviewDto(rating = 5, text = "Great service!")

        whenever(bookingRepository.findById(bookingId)).thenReturn(Optional.of(booking))
        whenever(reviewRepository.existsByBookingId(bookingId)).thenReturn(false)
        whenever(reviewRepository.save(any<Review>())).thenAnswer {
            val r = it.arguments[0] as Review
            setId(r, reviewId)
            r
        }

        val result = reviewService.createReview(clientUser, bookingId, dto)

        assertEquals(reviewId, result.id)
        assertEquals(5, result.rating)
        assertEquals("Great service!", result.text)
        assertEquals(clientId, result.clientId)
        assertEquals("Test Client", result.clientName)
    }

    @Test
    fun `createReview publishes REVIEW_CREATED event`() {
        val master = testMasterProfile()
        val booking = testBooking(BookingStatus.COMPLETED, master)
        val dto = CreateReviewDto(rating = 5, text = "Great!")

        whenever(bookingRepository.findById(bookingId)).thenReturn(Optional.of(booking))
        whenever(reviewRepository.existsByBookingId(bookingId)).thenReturn(false)
        whenever(reviewRepository.save(any<Review>())).thenAnswer {
            val r = it.arguments[0] as Review
            setId(r, reviewId)
            r
        }

        reviewService.createReview(clientUser, bookingId, dto)

        verify(outboxService).publish(argThat<DomainEvent> { this is DomainEvent.ReviewCreated })
    }

    @Test
    fun `createReview throws when booking not found`() {
        whenever(bookingRepository.findById(bookingId)).thenReturn(Optional.empty())

        assertThrows(NotFoundException::class.java) {
            reviewService.createReview(clientUser, bookingId, CreateReviewDto(rating = 5))
        }
    }

    @Test
    fun `createReview throws when user is not the client of the booking`() {
        val otherUser = testUser(id = UUID.fromString("00000000-0000-0000-0000-000000000099"), role = Role.CLIENT)
        val booking = testBooking(BookingStatus.COMPLETED)

        whenever(bookingRepository.findById(bookingId)).thenReturn(Optional.of(booking))

        assertThrows(NotFoundException::class.java) {
            reviewService.createReview(otherUser, bookingId, CreateReviewDto(rating = 4))
        }
    }

    @Test
    fun `createReview throws when booking is not COMPLETED`() {
        val booking = testBooking(BookingStatus.CONFIRMED)

        whenever(bookingRepository.findById(bookingId)).thenReturn(Optional.of(booking))

        assertThrows(BusinessRuleException::class.java) {
            reviewService.createReview(clientUser, bookingId, CreateReviewDto(rating = 3))
        }
    }

    @Test
    fun `createReview throws when review already exists`() {
        val booking = testBooking(BookingStatus.COMPLETED)

        whenever(bookingRepository.findById(bookingId)).thenReturn(Optional.of(booking))
        whenever(reviewRepository.existsByBookingId(bookingId)).thenReturn(true)

        assertThrows(BusinessRuleException::class.java) {
            reviewService.createReview(clientUser, bookingId, CreateReviewDto(rating = 5))
        }
    }

    // --- getReviewsForMaster ---

    @Test
    fun `getReviewsForMaster returns list of reviews`() {
        val master = testMasterProfile()
        val booking = testBooking(BookingStatus.COMPLETED, master)
        val review = Review(
            booking = booking,
            client = clientUser,
            master = master,
            rating = 4,
            text = "Nice",
        ).also { setId(it, reviewId) }

        whenever(reviewRepository.findAllByMasterIdOrderByCreatedAtDesc(masterId)).thenReturn(listOf(review))

        val result = reviewService.getReviewsForMaster(masterId)

        assertEquals(1, result.size)
        assertEquals(4, result[0].rating)
        assertEquals("Nice", result[0].text)
    }

    // --- getReviewForBooking ---

    @Test
    fun `getReviewForBooking returns null when no review`() {
        whenever(reviewRepository.findByBookingId(bookingId)).thenReturn(null)

        val result = reviewService.getReviewForBooking(bookingId)

        assertNull(result)
    }
}
