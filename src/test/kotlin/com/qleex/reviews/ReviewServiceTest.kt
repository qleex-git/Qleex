package com.qleex.reviews

import com.qleex.audit.AuditService
import com.qleex.bookings.entity.Booking
import com.qleex.bookings.enums.BookingStatus
import com.qleex.bookings.repository.BookingRepository
import com.qleex.common.exception.BusinessRuleException
import com.qleex.common.exception.NotFoundException
import com.qleex.common.outbox.DomainEvent
import com.qleex.common.outbox.OutboxService
import com.qleex.masters.entity.MasterProfile
import com.qleex.masters.entity.MasterService
import com.qleex.masters.repository.MasterProfileRepository
import com.qleex.reviews.dto.CreateReviewDto
import com.qleex.reviews.dto.CreateReviewReplyDto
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
import org.springframework.data.domain.PageImpl
import org.springframework.data.domain.PageRequest
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.*

@ExtendWith(MockitoExtension::class)
class ReviewServiceTest {

    @Mock lateinit var reviewRepository: ReviewRepository
    @Mock lateinit var bookingRepository: BookingRepository
    @Mock lateinit var masterProfileRepository: MasterProfileRepository
    @Mock lateinit var outboxService: OutboxService
    @Mock lateinit var auditService: AuditService

    private val fixedClock = Clock.fixed(Instant.parse("2025-06-01T12:00:00Z"), ZoneOffset.UTC)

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

    private val clientUser = testUser(id = clientId, role = Role.CLIENT, name = "Test Client", telegramClientChatId = 456L)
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

    private fun testReview(
        master: MasterProfile = testMasterProfile(),
        booking: Booking = testBooking(master = master),
    ): Review {
        val review = Review(
            booking = booking,
            client = clientUser,
            master = master,
            rating = 4,
            text = "Nice",
        )
        setId(review, reviewId)
        return review
    }

    @BeforeEach
    fun setUp() {
        reviewService = ReviewService(
            reviewRepository, bookingRepository, masterProfileRepository,
            outboxService, auditService, fixedClock,
        )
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

    // --- replyToReview ---

    @Test
    fun `replyToReview succeeds for review's master`() {
        val master = testMasterProfile()
        val review = testReview(master)
        val dto = CreateReviewReplyDto(text = "Thank you!")

        whenever(reviewRepository.findById(reviewId)).thenReturn(Optional.of(review))
        whenever(masterProfileRepository.findByUserId(masterUserId)).thenReturn(master)
        whenever(reviewRepository.save(any<Review>())).thenAnswer { it.arguments[0] }

        val result = reviewService.replyToReview(masterUser, reviewId, dto)

        assertEquals("Thank you!", result.masterReply)
        assertNotNull(result.masterReplyAt)
    }

    @Test
    fun `replyToReview sets masterReplyAt via clock`() {
        val master = testMasterProfile()
        val review = testReview(master)
        val dto = CreateReviewReplyDto(text = "Thanks!")

        whenever(reviewRepository.findById(reviewId)).thenReturn(Optional.of(review))
        whenever(masterProfileRepository.findByUserId(masterUserId)).thenReturn(master)
        whenever(reviewRepository.save(any<Review>())).thenAnswer { it.arguments[0] }

        reviewService.replyToReview(masterUser, reviewId, dto)

        assertEquals(Instant.parse("2025-06-01T12:00:00Z"), review.masterReplyAt)
    }

    @Test
    fun `replyToReview publishes REVIEW_REPLY event`() {
        val master = testMasterProfile()
        val review = testReview(master)
        val dto = CreateReviewReplyDto(text = "Thanks!")

        whenever(reviewRepository.findById(reviewId)).thenReturn(Optional.of(review))
        whenever(masterProfileRepository.findByUserId(masterUserId)).thenReturn(master)
        whenever(reviewRepository.save(any<Review>())).thenAnswer { it.arguments[0] }

        reviewService.replyToReview(masterUser, reviewId, dto)

        verify(outboxService).publish(argThat<DomainEvent> {
            this is DomainEvent.ReviewReply && this.aggregateId == reviewId
        })
    }

    @Test
    fun `replyToReview logs audit event`() {
        val master = testMasterProfile()
        val review = testReview(master)
        val dto = CreateReviewReplyDto(text = "Thanks!")

        whenever(reviewRepository.findById(reviewId)).thenReturn(Optional.of(review))
        whenever(masterProfileRepository.findByUserId(masterUserId)).thenReturn(master)
        whenever(reviewRepository.save(any<Review>())).thenAnswer { it.arguments[0] }

        reviewService.replyToReview(masterUser, reviewId, dto)

        verify(auditService).log(
            eq("REVIEW_REPLY_CREATED"), eq(masterUserId), eq("REVIEW"), eq(reviewId.toString()),
            any(), isNull(), isNull(), isNull(), isNull(),
        )
    }

    @Test
    fun `replyToReview trims and normalizes reply text`() {
        val master = testMasterProfile()
        val review = testReview(master)
        val dto = CreateReviewReplyDto(text = "  Thank   you  ")

        whenever(reviewRepository.findById(reviewId)).thenReturn(Optional.of(review))
        whenever(masterProfileRepository.findByUserId(masterUserId)).thenReturn(master)
        whenever(reviewRepository.save(any<Review>())).thenAnswer { it.arguments[0] }

        val result = reviewService.replyToReview(masterUser, reviewId, dto)

        assertEquals("Thank you", result.masterReply)
    }

    @Test
    fun `replyToReview throws when review not found`() {
        whenever(reviewRepository.findById(reviewId)).thenReturn(Optional.empty())

        assertThrows(NotFoundException::class.java) {
            reviewService.replyToReview(masterUser, reviewId, CreateReviewReplyDto(text = "Hi"))
        }
    }

    @Test
    fun `replyToReview throws when master profile not found`() {
        whenever(reviewRepository.findById(reviewId)).thenReturn(Optional.of(testReview()))
        whenever(masterProfileRepository.findByUserId(masterUserId)).thenReturn(null)

        assertThrows(NotFoundException::class.java) {
            reviewService.replyToReview(masterUser, reviewId, CreateReviewReplyDto(text = "Hi"))
        }
    }

    @Test
    fun `replyToReview throws when review belongs to different master`() {
        val otherMaster = MasterProfile(user = masterUser, displayName = "Other", city = "SPB")
        setId(otherMaster, UUID.fromString("00000000-0000-0000-0000-000000000099"))

        val review = testReview() // uses default master with masterId
        whenever(reviewRepository.findById(reviewId)).thenReturn(Optional.of(review))
        whenever(masterProfileRepository.findByUserId(masterUserId)).thenReturn(otherMaster)

        assertThrows(NotFoundException::class.java) {
            reviewService.replyToReview(masterUser, reviewId, CreateReviewReplyDto(text = "Hi"))
        }
    }

    @Test
    fun `replyToReview throws when reply already exists`() {
        val master = testMasterProfile()
        val review = testReview(master)
        review.masterReply = "Already replied"
        review.masterReplyAt = Instant.now()

        whenever(reviewRepository.findById(reviewId)).thenReturn(Optional.of(review))
        whenever(masterProfileRepository.findByUserId(masterUserId)).thenReturn(master)

        assertThrows(BusinessRuleException::class.java) {
            reviewService.replyToReview(masterUser, reviewId, CreateReviewReplyDto(text = "Hi"))
        }
    }

    @Test
    fun `replyToReview throws when text is blank`() {
        val master = testMasterProfile()
        val review = testReview(master)

        whenever(reviewRepository.findById(reviewId)).thenReturn(Optional.of(review))
        whenever(masterProfileRepository.findByUserId(masterUserId)).thenReturn(master)

        assertThrows(BusinessRuleException::class.java) {
            reviewService.replyToReview(masterUser, reviewId, CreateReviewReplyDto(text = "   "))
        }
    }

    // --- getReviewsForMaster ---

    @Test
    fun `getReviewsForMaster returns list of reviews`() {
        val master = testMasterProfile()
        val review = testReview(master)

        whenever(reviewRepository.findAllByMasterIdOrderByCreatedAtDesc(masterId)).thenReturn(listOf(review))

        val result = reviewService.getReviewsForMaster(masterId)

        assertEquals(1, result.size)
        assertEquals(4, result[0].rating)
        assertEquals("Nice", result[0].text)
    }

    // --- getReviewsForCurrentMaster ---

    @Test
    fun `getReviewsForCurrentMaster returns paginated reviews unreplied first`() {
        val master = testMasterProfile()
        val review = testReview(master)
        val page = PageImpl(listOf(review), PageRequest.of(0, 20), 1)

        whenever(masterProfileRepository.findByUserId(masterUserId)).thenReturn(master)
        whenever(reviewRepository.findAllByMasterIdUnrepliedFirst(eq(masterId), any())).thenReturn(page)

        val result = reviewService.getReviewsForCurrentMaster(masterUser, 0, 20)

        assertEquals(1, result.size)
        assertEquals(reviewId, result[0].id)
    }

    @Test
    fun `getReviewsForCurrentMaster throws when no profile`() {
        whenever(masterProfileRepository.findByUserId(masterUserId)).thenReturn(null)

        assertThrows(NotFoundException::class.java) {
            reviewService.getReviewsForCurrentMaster(masterUser, 0, 20)
        }
    }

    // --- getReviewForBooking ---

    @Test
    fun `getReviewForBooking returns null when no review`() {
        whenever(reviewRepository.findByBookingId(bookingId)).thenReturn(null)

        val result = reviewService.getReviewForBooking(bookingId)

        assertNull(result)
    }
}
