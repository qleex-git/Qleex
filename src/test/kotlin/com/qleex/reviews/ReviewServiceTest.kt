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
import com.qleex.reviews.dto.ModerateReviewDto
import com.qleex.reviews.dto.ReviewSort
import com.qleex.reviews.entity.Review
import com.qleex.reviews.enums.ReviewModerationStatus
import com.qleex.reviews.repository.ReviewRepository
import com.qleex.reviews.repository.ReviewStatsProjection
import com.qleex.testUser
import com.qleex.users.enums.Role
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.junit.jupiter.MockitoSettings
import org.mockito.kotlin.*
import org.mockito.quality.Strictness
import org.springframework.data.domain.PageImpl
import org.springframework.data.domain.PageRequest
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.time.temporal.ChronoUnit
import java.util.*

@ExtendWith(MockitoExtension::class)
@MockitoSettings(strictness = Strictness.LENIENT)
class ReviewServiceTest {

    @Mock lateinit var reviewRepository: ReviewRepository

    @Mock lateinit var reviewPhotoRepository: com.qleex.reviews.repository.ReviewPhotoRepository

    @Mock lateinit var bookingRepository: BookingRepository

    @Mock lateinit var masterProfileRepository: MasterProfileRepository

    @Mock lateinit var outboxService: OutboxService

    @Mock lateinit var auditService: AuditService

    @Mock lateinit var storageService: com.qleex.storage.StorageService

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
    private val adminUser = testUser(id = UUID.fromString("00000000-0000-0000-0000-000000000003"), role = Role.ADMIN)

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
        completedAt: Instant? = Instant.parse("2025-05-30T12:00:00Z"),
    ): Booking {
        val booking = Booking(
            client = clientUser,
            master = master,
            service = service,
            startsAt = Instant.parse("2025-06-01T10:00:00Z"),
            endsAt = Instant.parse("2025-06-01T11:00:00Z"),
            status = status,
        )
        booking.completedAt = completedAt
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
        whenever(reviewPhotoRepository.findAllByReviewIdIn(any())).thenReturn(emptyList())
        whenever(reviewPhotoRepository.findByReviewIdOrderBySortOrder(any())).thenReturn(emptyList())
        reviewService = ReviewService(
            reviewRepository, reviewPhotoRepository, bookingRepository,
            masterProfileRepository, outboxService, auditService,
            storageService, tools.jackson.databind.json.JsonMapper.builder().build(), fixedClock,
        )
    }

    // --- createReview ---

    @Test
    fun `createReview succeeds for completed booking within window`() {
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
    fun `createReview auto-publishes (APPROVED) when pre-moderation is off (default)`() {
        val booking = testBooking(BookingStatus.COMPLETED, testMasterProfile())
        whenever(bookingRepository.findById(bookingId)).thenReturn(Optional.of(booking))
        whenever(reviewRepository.existsByBookingId(bookingId)).thenReturn(false)
        whenever(reviewRepository.save(any<Review>())).thenAnswer { (it.arguments[0] as Review).also { r -> setId(r, reviewId) } }

        reviewService.createReview(clientUser, bookingId, CreateReviewDto(rating = 5))

        verify(reviewRepository).save(argThat<Review> { moderationStatus == ReviewModerationStatus.APPROVED })
    }

    @Test
    fun `createReview starts PENDING_REVIEW when pre-moderation is on`() {
        val moderated = ReviewService(
            reviewRepository, reviewPhotoRepository, bookingRepository,
            masterProfileRepository, outboxService, auditService,
            storageService, tools.jackson.databind.json.JsonMapper.builder().build(), fixedClock,
            ReviewModerationFeatureFlag(ReviewModerationProperties(enabled = true)),
        )
        val booking = testBooking(BookingStatus.COMPLETED, testMasterProfile())
        whenever(bookingRepository.findById(bookingId)).thenReturn(Optional.of(booking))
        whenever(reviewRepository.existsByBookingId(bookingId)).thenReturn(false)
        whenever(reviewRepository.save(any<Review>())).thenAnswer { (it.arguments[0] as Review).also { r -> setId(r, reviewId) } }

        moderated.createReview(clientUser, bookingId, CreateReviewDto(rating = 5))

        verify(reviewRepository).save(argThat<Review> { moderationStatus == ReviewModerationStatus.PENDING_REVIEW })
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

    @Test
    fun `createReview throws when review window expired`() {
        val booking = testBooking(
            BookingStatus.COMPLETED,
            completedAt = Instant.parse("2025-04-01T12:00:00Z"), // 61 days ago
        )

        whenever(bookingRepository.findById(bookingId)).thenReturn(Optional.of(booking))
        whenever(reviewRepository.existsByBookingId(bookingId)).thenReturn(false)

        val ex = assertThrows(BusinessRuleException::class.java) {
            reviewService.createReview(clientUser, bookingId, CreateReviewDto(rating = 5))
        }
        assertEquals("Время для отзыва истекло", ex.message)
    }

    @Test
    fun `createReview succeeds at boundary of 30 day window`() {
        // completedAt exactly 30 days ago — should still be allowed (not after deadline)
        val completedAt = Instant.parse("2025-06-01T12:00:00Z").minus(30, ChronoUnit.DAYS)
        val booking = testBooking(BookingStatus.COMPLETED, completedAt = completedAt)

        whenever(bookingRepository.findById(bookingId)).thenReturn(Optional.of(booking))
        whenever(reviewRepository.existsByBookingId(bookingId)).thenReturn(false)
        whenever(reviewRepository.save(any<Review>())).thenAnswer {
            val r = it.arguments[0] as Review
            setId(r, reviewId)
            r
        }

        val result = reviewService.createReview(clientUser, bookingId, CreateReviewDto(rating = 5))
        assertNotNull(result)
    }

    @Test
    fun `createReview throws when completedAt is null`() {
        val booking = testBooking(BookingStatus.COMPLETED, completedAt = null)

        whenever(bookingRepository.findById(bookingId)).thenReturn(Optional.of(booking))
        whenever(reviewRepository.existsByBookingId(bookingId)).thenReturn(false)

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

    // --- editReply ---

    @Test
    fun `editReply succeeds within 24h window`() {
        val master = testMasterProfile()
        val review = testReview(master)
        review.masterReply = "Original reply"
        review.masterReplyAt = Instant.parse("2025-06-01T11:00:00Z") // 1 hour ago

        whenever(reviewRepository.findById(reviewId)).thenReturn(Optional.of(review))
        whenever(masterProfileRepository.findByUserId(masterUserId)).thenReturn(master)
        whenever(reviewRepository.save(any<Review>())).thenAnswer { it.arguments[0] }

        val result = reviewService.editReply(masterUser, reviewId, CreateReviewReplyDto(text = "Updated reply"))

        assertEquals("Updated reply", result.masterReply)
        assertNotNull(result.masterReplyEditedAt)
        assertEquals(Instant.parse("2025-06-01T11:00:00Z"), review.masterReplyAt) // unchanged
    }

    @Test
    fun `editReply succeeds at exact 24h boundary`() {
        val master = testMasterProfile()
        val review = testReview(master)
        review.masterReply = "Original"
        review.masterReplyAt = Instant.parse("2025-05-31T12:00:00Z") // exactly 24h ago

        whenever(reviewRepository.findById(reviewId)).thenReturn(Optional.of(review))
        whenever(masterProfileRepository.findByUserId(masterUserId)).thenReturn(master)
        whenever(reviewRepository.save(any<Review>())).thenAnswer { it.arguments[0] }

        // Should succeed — !now.isAfter(replyAt + 24h) when now == replyAt + 24h
        val result = reviewService.editReply(masterUser, reviewId, CreateReviewReplyDto(text = "Edited"))
        assertEquals("Edited", result.masterReply)
    }

    @Test
    fun `editReply throws when 24h window expired`() {
        val master = testMasterProfile()
        val review = testReview(master)
        review.masterReply = "Old reply"
        review.masterReplyAt = Instant.parse("2025-05-31T11:59:59Z") // 24h + 1s ago

        whenever(reviewRepository.findById(reviewId)).thenReturn(Optional.of(review))
        whenever(masterProfileRepository.findByUserId(masterUserId)).thenReturn(master)

        assertThrows(BusinessRuleException::class.java) {
            reviewService.editReply(masterUser, reviewId, CreateReviewReplyDto(text = "Edit"))
        }
    }

    @Test
    fun `editReply throws when no reply exists`() {
        val master = testMasterProfile()
        val review = testReview(master) // no reply set

        whenever(reviewRepository.findById(reviewId)).thenReturn(Optional.of(review))
        whenever(masterProfileRepository.findByUserId(masterUserId)).thenReturn(master)

        assertThrows(BusinessRuleException::class.java) {
            reviewService.editReply(masterUser, reviewId, CreateReviewReplyDto(text = "Edit"))
        }
    }

    @Test
    fun `editReply preserves masterReplyAt and sets masterReplyEditedAt`() {
        val master = testMasterProfile()
        val review = testReview(master)
        val originalReplyAt = Instant.parse("2025-06-01T11:00:00Z")
        review.masterReply = "Original"
        review.masterReplyAt = originalReplyAt

        whenever(reviewRepository.findById(reviewId)).thenReturn(Optional.of(review))
        whenever(masterProfileRepository.findByUserId(masterUserId)).thenReturn(master)
        whenever(reviewRepository.save(any<Review>())).thenAnswer { it.arguments[0] }

        reviewService.editReply(masterUser, reviewId, CreateReviewReplyDto(text = "Updated"))

        assertEquals(originalReplyAt, review.masterReplyAt) // NOT mutated
        assertEquals(Instant.parse("2025-06-01T12:00:00Z"), review.masterReplyEditedAt) // set via clock
    }

    @Test
    fun `editReply logs audit event`() {
        val master = testMasterProfile()
        val review = testReview(master)
        review.masterReply = "Original"
        review.masterReplyAt = Instant.parse("2025-06-01T11:00:00Z")

        whenever(reviewRepository.findById(reviewId)).thenReturn(Optional.of(review))
        whenever(masterProfileRepository.findByUserId(masterUserId)).thenReturn(master)
        whenever(reviewRepository.save(any<Review>())).thenAnswer { it.arguments[0] }

        reviewService.editReply(masterUser, reviewId, CreateReviewReplyDto(text = "Updated"))

        verify(auditService).log(
            eq("REVIEW_REPLY_EDITED"), eq(masterUserId), eq("REVIEW"), eq(reviewId.toString()),
            isNull(), isNull(), isNull(), isNull(), isNull(),
        )
    }

    // --- getReviewsForMaster ---

    @Test
    fun `getReviewsForMaster returns only APPROVED reviews`() {
        val master = testMasterProfile()
        val approvedReview = testReview(master)
        val rejectedReview = testReview(master)
        rejectedReview.moderationStatus = ReviewModerationStatus.REJECTED

        whenever(reviewRepository.findAllByMasterIdOrderByCreatedAtDesc(masterId))
            .thenReturn(listOf(approvedReview, rejectedReview))

        val result = reviewService.getReviewsForMaster(masterId)

        assertEquals(1, result.size)
        assertEquals(4, result[0].rating)
    }

    // --- getReviewsForCurrentMaster ---

    @Test
    fun `getReviewsForCurrentMaster returns paginated reviews unreplied first with moderation status`() {
        val master = testMasterProfile()
        val review = testReview(master)
        val page = PageImpl(listOf(review), PageRequest.of(0, 20), 1)

        whenever(masterProfileRepository.findByUserId(masterUserId)).thenReturn(master)
        whenever(reviewRepository.findAllByMasterIdUnrepliedFirst(eq(masterId), any())).thenReturn(page)

        val result = reviewService.getReviewsForCurrentMaster(masterUser, 0, 20)

        assertEquals(1, result.size)
        assertEquals(reviewId, result[0].id)
        assertEquals("APPROVED", result[0].moderationStatus) // master sees moderation status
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

    // --- getReviewsForMasterPaginated ---

    @Test
    fun `getReviewsForMasterPaginated returns paged result with filters echoed`() {
        val master = testMasterProfile()
        val review = testReview(master)
        val page = PageImpl(listOf(review), PageRequest.of(0, 10), 1)

        whenever(reviewRepository.findPublicReviewsNewest(eq(masterId), isNull(), eq(false), any()))
            .thenReturn(page)

        val result = reviewService.getReviewsForMasterPaginated(masterId, 0, 10, null, false, ReviewSort.NEWEST)

        assertEquals(1, result.reviews.size)
        assertEquals(0, result.page)
        assertEquals(10, result.size)
        assertEquals(1, result.totalCount)
        assertEquals(1, result.totalPages)
        assertFalse(result.hasNext)
        assertFalse(result.hasPrevious)
        assertEquals("NEWEST", result.sort)
        assertNull(result.filters.minRating)
        assertFalse(result.filters.withTextOnly)
    }

    @Test
    fun `getReviewsForMasterPaginated uses correct sort method`() {
        val page = PageImpl<Review>(emptyList(), PageRequest.of(0, 10), 0)

        whenever(reviewRepository.findPublicReviewsHighest(eq(masterId), eq(4), eq(true), any()))
            .thenReturn(page)

        val result = reviewService.getReviewsForMasterPaginated(masterId, 0, 10, 4, true, ReviewSort.HIGHEST)

        assertEquals("HIGHEST", result.sort)
        assertEquals(4, result.filters.minRating)
        assertTrue(result.filters.withTextOnly)
        verify(reviewRepository).findPublicReviewsHighest(eq(masterId), eq(4), eq(true), any())
    }

    // --- getReviewSummary ---

    @Test
    fun `getReviewSummary returns null fields when no reviews`() {
        whenever(reviewRepository.countApprovedByMasterId(masterId)).thenReturn(0)

        val result = reviewService.getReviewSummary(masterId)

        assertNull(result.averageRating)
        assertEquals(0, result.totalCount)
        assertNull(result.replyRate)
        assertEquals(0, result.withTextCount)
        assertEquals(5, result.distribution.size)
        result.distribution.forEach { assertEquals(0, it.count) }
    }

    @Test
    fun `getReviewSummary computes correct stats`() {
        whenever(reviewRepository.countApprovedByMasterId(masterId)).thenReturn(10)
        whenever(reviewRepository.averageRatingByMasterId(masterId)).thenReturn(4.567)
        whenever(reviewRepository.ratingDistribution(masterId)).thenReturn(listOf(
            object : ReviewStatsProjection { override fun getRating() = 3; override fun getCount() = 2L },
            object : ReviewStatsProjection { override fun getRating() = 5; override fun getCount() = 8L },
        ))
        whenever(reviewRepository.countApprovedWithReply(masterId)).thenReturn(4)
        whenever(reviewRepository.countApprovedWithText(masterId)).thenReturn(7)

        val result = reviewService.getReviewSummary(masterId)

        assertEquals(4.6, result.averageRating) // rounded to 1 decimal
        assertEquals(10, result.totalCount)
        assertEquals(0.4, result.replyRate)
        assertEquals(7, result.withTextCount)
        // distribution ordered 1→5, missing ratings filled with 0
        assertEquals(1, result.distribution[0].rating)
        assertEquals(0, result.distribution[0].count)
        assertEquals(3, result.distribution[2].rating)
        assertEquals(2, result.distribution[2].count)
        assertEquals(5, result.distribution[4].rating)
        assertEquals(8, result.distribution[4].count)
    }

    // --- moderateReview ---

    @Test
    fun `moderateReview rejects with reason`() {
        val review = testReview()
        whenever(reviewRepository.findById(reviewId)).thenReturn(Optional.of(review))
        whenever(reviewRepository.save(any<Review>())).thenAnswer { it.arguments[0] }

        reviewService.moderateReview(
            reviewId,
            ModerateReviewDto(status = ReviewModerationStatus.REJECTED, reason = "Нецензурная лексика"),
            adminUser,
        )

        assertEquals(ReviewModerationStatus.REJECTED, review.moderationStatus)
        assertEquals("Нецензурная лексика", review.moderationReason)
        assertEquals(adminUser.id, review.moderatedBy)
        assertNotNull(review.moderatedAt)
    }

    @Test
    fun `moderateReview approves and clears reason`() {
        val review = testReview()
        review.moderationStatus = ReviewModerationStatus.REJECTED
        review.moderationReason = "Old reason"

        whenever(reviewRepository.findById(reviewId)).thenReturn(Optional.of(review))
        whenever(reviewRepository.save(any<Review>())).thenAnswer { it.arguments[0] }

        reviewService.moderateReview(
            reviewId,
            ModerateReviewDto(status = ReviewModerationStatus.APPROVED),
            adminUser,
        )

        assertEquals(ReviewModerationStatus.APPROVED, review.moderationStatus)
        assertNull(review.moderationReason) // cleared
    }

    @Test
    fun `moderateReview throws when rejecting without reason`() {
        val review = testReview()
        whenever(reviewRepository.findById(reviewId)).thenReturn(Optional.of(review))

        assertThrows(BusinessRuleException::class.java) {
            reviewService.moderateReview(
                reviewId,
                ModerateReviewDto(status = ReviewModerationStatus.REJECTED, reason = null),
                adminUser,
            )
        }
    }

    @Test
    fun `moderateReview throws when reason too short`() {
        val review = testReview()
        whenever(reviewRepository.findById(reviewId)).thenReturn(Optional.of(review))

        assertThrows(BusinessRuleException::class.java) {
            reviewService.moderateReview(
                reviewId,
                ModerateReviewDto(status = ReviewModerationStatus.REJECTED, reason = "Bad"),
                adminUser,
            )
        }
    }

    @Test
    fun `moderateReview logs audit`() {
        val review = testReview()
        whenever(reviewRepository.findById(reviewId)).thenReturn(Optional.of(review))
        whenever(reviewRepository.save(any<Review>())).thenAnswer { it.arguments[0] }

        reviewService.moderateReview(
            reviewId,
            ModerateReviewDto(status = ReviewModerationStatus.APPROVED),
            adminUser,
        )

        verify(auditService).log(
            eq("REVIEW_MODERATED"), eq(adminUser.id), eq("REVIEW"), eq(reviewId.toString()),
            any(), isNull(), isNull(), isNull(), isNull(),
        )
    }

    // --- refreshMasterRatingCache (B-BE-H2) ---

    @Test
    fun `createReview refreshes master rating cache via SQL UPDATE`() {
        // B-BE-H2: every successful createReview must trigger
        // masterProfileRepository.refreshRatingCache so the denormalized
        // avg_rating + review_count on master_profiles stay in sync.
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

        verify(masterProfileRepository).refreshRatingCache(masterId)
    }

    @Test
    fun `moderateReview refreshes master rating cache on APPROVED transition`() {
        // B-BE-H2: APPROVED status flip changes the cached avg (which only
        // averages APPROVED reviews); cache must be recomputed.
        val review = testReview()
        whenever(reviewRepository.findById(reviewId)).thenReturn(Optional.of(review))
        whenever(reviewRepository.save(any<Review>())).thenAnswer { it.arguments[0] }

        reviewService.moderateReview(
            reviewId,
            ModerateReviewDto(status = ReviewModerationStatus.APPROVED),
            adminUser,
        )

        verify(masterProfileRepository).refreshRatingCache(masterId)
    }

    @Test
    fun `moderateReview refreshes master rating cache on REJECTED transition`() {
        // A previously-approved review being rejected must remove its
        // contribution from avg_rating — same refresh path.
        val review = testReview()
        review.moderationStatus = ReviewModerationStatus.APPROVED
        whenever(reviewRepository.findById(reviewId)).thenReturn(Optional.of(review))
        whenever(reviewRepository.save(any<Review>())).thenAnswer { it.arguments[0] }

        reviewService.moderateReview(
            reviewId,
            ModerateReviewDto(
                status = ReviewModerationStatus.REJECTED,
                reason = "Inappropriate language",
            ),
            adminUser,
        )

        verify(masterProfileRepository).refreshRatingCache(masterId)
    }

    @Test
    fun `replyToReview does not touch rating cache`() {
        // Reply changes don't affect rating or count — refresh would be wasted work.
        val review = testReview()
        review.moderationStatus = ReviewModerationStatus.APPROVED
        val masterProfile = testMasterProfile()
        whenever(reviewRepository.findById(reviewId)).thenReturn(Optional.of(review))
        whenever(masterProfileRepository.findByUserId(masterUserId)).thenReturn(masterProfile)
        whenever(reviewRepository.save(any<Review>())).thenAnswer { it.arguments[0] }

        reviewService.replyToReview(masterUser, reviewId, CreateReviewReplyDto(text = "Спасибо!"))

        verify(masterProfileRepository, never()).refreshRatingCache(any())
    }

    // --- public showcase ---

    @Test
    fun `getPublicShowcase masks client names and maps reviews + real stats`() {
        whenever(reviewRepository.findApprovedShowcase(any())).thenReturn(listOf(testReview()))
        whenever(reviewRepository.averageApprovedRating()).thenReturn(4.57)
        whenever(reviewRepository.countApprovedShowcase()).thenReturn(10L)
        whenever(reviewRepository.countDistinctMastersWithApproved()).thenReturn(3L)

        val result = reviewService.getPublicShowcase(12)

        assertEquals(1, result.reviews.size)
        val card = result.reviews[0]
        assertEquals("Test C.", card.clientName) // "Test Client" → first name + last initial
        assertEquals("Master", card.masterName)
        assertEquals("Haircut", card.serviceName)
        assertEquals(4, card.rating)
        assertEquals("Nice", card.text)
        assertEquals(4.6, result.stats.averageRating!!, 0.001) // 4.57 rounded to 1dp
        assertEquals(10L, result.stats.totalReviews)
        assertEquals(3L, result.stats.mastersCount)
    }
}
