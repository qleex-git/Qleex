package com.qleex.reviews

import com.qleex.audit.AuditService
import com.qleex.bookings.entity.Booking
import com.qleex.bookings.enums.BookingStatus
import com.qleex.bookings.repository.BookingRepository
import com.qleex.common.exception.BusinessRuleException
import com.qleex.common.exception.NotFoundException
import com.qleex.common.outbox.OutboxService
import com.qleex.masters.entity.MasterProfile
import com.qleex.masters.entity.MasterService
import com.qleex.masters.repository.MasterProfileRepository
import com.qleex.reviews.dto.CreateReviewDto
import com.qleex.reviews.entity.Review
import com.qleex.reviews.entity.ReviewPhoto
import com.qleex.reviews.repository.ReviewPhotoRepository
import com.qleex.reviews.repository.ReviewRepository
import com.qleex.storage.StorageService
import com.qleex.testUser
import com.qleex.users.enums.Role
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.kotlin.*
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.*

@ExtendWith(MockitoExtension::class)
class ReviewPhotoServiceTest {

    @Mock lateinit var reviewRepository: ReviewRepository

    @Mock lateinit var reviewPhotoRepository: ReviewPhotoRepository

    @Mock lateinit var bookingRepository: BookingRepository

    @Mock lateinit var masterProfileRepository: MasterProfileRepository

    @Mock lateinit var outboxService: OutboxService

    @Mock lateinit var auditService: AuditService

    @Mock lateinit var storageService: StorageService

    private val fixedClock = Clock.fixed(Instant.parse("2025-06-01T12:00:00Z"), ZoneOffset.UTC)

    private lateinit var reviewService: ReviewService

    private val clientId = UUID.fromString("00000000-0000-0000-0000-000000000001")
    private val masterUserId = UUID.fromString("00000000-0000-0000-0000-000000000002")
    private val masterId = UUID.fromString("00000000-0000-0000-0000-000000000010")
    private val serviceId = UUID.fromString("00000000-0000-0000-0000-000000000020")
    private val bookingId = UUID.fromString("00000000-0000-0000-0000-000000000040")
    private val reviewId = UUID.fromString("00000000-0000-0000-0000-000000000050")
    private val photoId1 = UUID.fromString("00000000-0000-0000-0000-000000000061")
    private val photoId2 = UUID.fromString("00000000-0000-0000-0000-000000000062")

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
        reviewService = ReviewService(
            reviewRepository, reviewPhotoRepository, bookingRepository,
            masterProfileRepository, outboxService, auditService,
            storageService, tools.jackson.databind.json.JsonMapper.builder().build(), fixedClock,
        )
    }

    @Test
    fun `createReviewWithPhotos success`() {
        val master = testMasterProfile()
        val booking = testBooking(BookingStatus.COMPLETED, master)
        val keys = listOf(
            "review-photos/$clientId/photo1.jpg",
            "review-photos/$clientId/photo2.jpg",
        )
        val dto = CreateReviewDto(rating = 5, text = "Great!", photoStorageKeys = keys)

        whenever(bookingRepository.findById(bookingId)).thenReturn(Optional.of(booking))
        whenever(reviewRepository.existsByBookingId(bookingId)).thenReturn(false)
        whenever(reviewRepository.save(any<Review>())).thenAnswer {
            val r = it.arguments[0] as Review
            setId(r, reviewId)
            r
        }
        whenever(storageService.verifyObjectExists(any())).thenReturn(true)
        whenever(storageService.getPublicUrl(any())).thenAnswer { "https://cdn.example.com/${it.arguments[0]}" }
        whenever(reviewPhotoRepository.saveAll(any<List<ReviewPhoto>>())).thenAnswer {
            @Suppress("UNCHECKED_CAST")
            val photos = it.arguments[0] as List<ReviewPhoto>
            photos.forEachIndexed { i, p -> setId(p, if (i == 0) photoId1 else photoId2) }
            photos
        }

        val result = reviewService.createReview(clientUser, bookingId, dto)

        assertEquals(2, result.photos.size)
        assertEquals(0, result.photos[0].sortOrder)
        assertEquals(1, result.photos[1].sortOrder)
        assertTrue(result.photos[0].photoUrl.contains("photo1.jpg"))
    }

    @Test
    fun `createReviewWithPhotos maxFive exceeded`() {
        val master = testMasterProfile()
        val booking = testBooking(BookingStatus.COMPLETED, master)
        val keys = (1..6).map { "review-photos/$clientId/photo$it.jpg" }
        val dto = CreateReviewDto(rating = 5, text = "Great!", photoStorageKeys = keys)

        whenever(bookingRepository.findById(bookingId)).thenReturn(Optional.of(booking))
        whenever(reviewRepository.existsByBookingId(bookingId)).thenReturn(false)

        val ex = assertThrows(BusinessRuleException::class.java) {
            reviewService.createReview(clientUser, bookingId, dto)
        }
        assertTrue(ex.message!!.contains("5"))
    }

    @Test
    fun `createReviewWithPhotos invalidKey rollsBack`() {
        val master = testMasterProfile()
        val booking = testBooking(BookingStatus.COMPLETED, master)
        val keys = listOf("review-photos/$clientId/photo1.jpg")
        val dto = CreateReviewDto(rating = 5, text = "Great!", photoStorageKeys = keys)

        whenever(bookingRepository.findById(bookingId)).thenReturn(Optional.of(booking))
        whenever(reviewRepository.existsByBookingId(bookingId)).thenReturn(false)
        whenever(reviewRepository.save(any<Review>())).thenAnswer {
            val r = it.arguments[0] as Review
            setId(r, reviewId)
            r
        }
        whenever(storageService.verifyObjectExists(any())).thenReturn(false)

        assertThrows(BusinessRuleException::class.java) {
            reviewService.createReview(clientUser, bookingId, dto)
        }
    }

    @Test
    fun `createReviewWithPhotos wrongOwnership rejected`() {
        val master = testMasterProfile()
        val booking = testBooking(BookingStatus.COMPLETED, master)
        val otherUserId = UUID.fromString("00000000-0000-0000-0000-000000000099")
        val keys = listOf("review-photos/$otherUserId/photo1.jpg")
        val dto = CreateReviewDto(rating = 5, text = "Nice", photoStorageKeys = keys)

        whenever(bookingRepository.findById(bookingId)).thenReturn(Optional.of(booking))
        whenever(reviewRepository.existsByBookingId(bookingId)).thenReturn(false)
        whenever(reviewRepository.save(any<Review>())).thenAnswer {
            val r = it.arguments[0] as Review
            setId(r, reviewId)
            r
        }

        assertThrows(BusinessRuleException::class.java) {
            reviewService.createReview(clientUser, bookingId, dto)
        }
    }

    @Test
    fun `createReviewWithPhotos photosInDto returns photos`() {
        val master = testMasterProfile()
        val booking = testBooking(BookingStatus.COMPLETED, master)
        val keys = listOf("review-photos/$clientId/photo1.jpg")
        val dto = CreateReviewDto(rating = 4, photoStorageKeys = keys)

        whenever(bookingRepository.findById(bookingId)).thenReturn(Optional.of(booking))
        whenever(reviewRepository.existsByBookingId(bookingId)).thenReturn(false)
        whenever(reviewRepository.save(any<Review>())).thenAnswer {
            val r = it.arguments[0] as Review
            setId(r, reviewId)
            r
        }
        whenever(storageService.verifyObjectExists(any())).thenReturn(true)
        whenever(storageService.getPublicUrl(any())).thenReturn("https://cdn.example.com/photo1.jpg")
        whenever(reviewPhotoRepository.saveAll(any<List<ReviewPhoto>>())).thenAnswer {
            @Suppress("UNCHECKED_CAST")
            val photos = it.arguments[0] as List<ReviewPhoto>
            photos.forEach { p -> setId(p, photoId1) }
            photos
        }

        val result = reviewService.createReview(clientUser, bookingId, dto)

        assertEquals(1, result.photos.size)
        assertEquals(photoId1, result.photos[0].id)
    }

    @Test
    fun `adminDeletePhoto success`() {
        val review = testReview()
        val photo = ReviewPhoto(
            review = review,
            photoUrl = "https://cdn.example.com/photo.jpg",
            storageKey = "review-photos/$clientId/photo.jpg",
            sortOrder = 0,
        )
        setId(photo, photoId1)

        whenever(reviewPhotoRepository.findByIdAndReviewId(photoId1, reviewId)).thenReturn(photo)

        reviewService.deleteReviewPhoto(adminUser, reviewId, photoId1)

        verify(storageService).deleteObject(photo.storageKey)
        verify(reviewPhotoRepository).delete(photo)
        verify(auditService).log(
            eq("REVIEW_PHOTO_DELETED"), eq(adminUser.id), eq("REVIEW"), eq(reviewId.toString()),
            any(), isNull(), isNull(), isNull(), isNull(),
        )
    }

    @Test
    fun `adminDeletePhoto notFound throws`() {
        whenever(reviewPhotoRepository.findByIdAndReviewId(photoId1, reviewId)).thenReturn(null)

        assertThrows(NotFoundException::class.java) {
            reviewService.deleteReviewPhoto(adminUser, reviewId, photoId1)
        }
    }

    @Test
    fun `batchLoadPhotos forMultipleReviews`() {
        val master = testMasterProfile()
        val review1 = testReview(master)
        val reviewId2 = UUID.fromString("00000000-0000-0000-0000-000000000051")
        val booking2 = Booking(
            client = clientUser,
            master = master,
            service = testMasterService(master),
            startsAt = Instant.parse("2025-06-02T10:00:00Z"),
            endsAt = Instant.parse("2025-06-02T11:00:00Z"),
            status = BookingStatus.COMPLETED,
        )
        booking2.completedAt = Instant.parse("2025-05-30T12:00:00Z")
        setId(booking2, UUID.fromString("00000000-0000-0000-0000-000000000041"))
        val review2 = Review(
            booking = booking2,
            client = clientUser,
            master = master,
            rating = 5,
            text = "Excellent",
        )
        setId(review2, reviewId2)

        val photo1 = ReviewPhoto(review = review1, photoUrl = "url1", storageKey = "key1", sortOrder = 0)
        setId(photo1, photoId1)
        val photo2 = ReviewPhoto(review = review2, photoUrl = "url2", storageKey = "key2", sortOrder = 0)
        setId(photo2, photoId2)

        whenever(reviewRepository.findAllByMasterIdOrderByCreatedAtDesc(masterId))
            .thenReturn(listOf(review1, review2))
        whenever(reviewPhotoRepository.findAllByReviewIdIn(listOf(reviewId, reviewId2)))
            .thenReturn(listOf(photo1, photo2))

        val result = reviewService.getReviewsForMaster(masterId)

        assertEquals(2, result.size)
        assertEquals(1, result[0].photos.size)
        assertEquals(photoId1, result[0].photos[0].id)
        assertEquals(1, result[1].photos.size)
        assertEquals(photoId2, result[1].photos[0].id)
    }
}
