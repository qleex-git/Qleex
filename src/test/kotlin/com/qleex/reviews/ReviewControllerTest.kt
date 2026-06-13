package com.qleex.reviews

import com.qleex.TestSecurityArgumentResolver
import com.qleex.common.exception.BusinessRuleException
import com.qleex.common.exception.NotFoundException
import com.qleex.mockUser
import com.qleex.reviews.dto.*
import com.qleex.security.JwtAuthFilter
import com.qleex.security.JwtService
import com.qleex.security.RateLimitFilter
import com.qleex.users.enums.Role
import org.junit.jupiter.api.Test
import org.mockito.kotlin.*
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest
import org.springframework.context.annotation.Import
import org.springframework.http.MediaType
import org.springframework.test.context.bean.override.mockito.MockitoBean
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.*
import java.time.Instant
import java.util.UUID

@WebMvcTest(ReviewController::class)
@AutoConfigureMockMvc(addFilters = false)
@Import(TestSecurityArgumentResolver::class)
class ReviewControllerTest {

    @Autowired lateinit var mockMvc: MockMvc

    @MockitoBean lateinit var reviewService: ReviewService

    @MockitoBean lateinit var masterReviewRequestService: com.qleex.bot.MasterReviewRequestService

    @MockitoBean lateinit var storageService: com.qleex.storage.StorageService

    @MockitoBean lateinit var jwtService: JwtService

    @MockitoBean lateinit var jwtAuthFilter: JwtAuthFilter

    @MockitoBean lateinit var rateLimitFilter: RateLimitFilter
    @MockitoBean lateinit var staffIpAllowlistFilter: com.qleex.security.StaffIpAllowlistFilter

    private val bookingId = UUID.fromString("00000000-0000-0000-0000-000000000040")
    private val masterId = UUID.fromString("00000000-0000-0000-0000-000000000010")
    private val reviewId = UUID.fromString("00000000-0000-0000-0000-000000000050")
    private val clientId = UUID.fromString("00000000-0000-0000-0000-000000000001")

    private fun sampleReviewDto() = ReviewDto(
        id = reviewId,
        clientId = clientId,
        clientName = "Test Client",
        rating = 5,
        text = "Great service!",
        serviceName = "Haircut",
        masterReply = null,
        masterReplyAt = null,
        createdAt = Instant.parse("2025-06-01T12:00:00Z"),
    )

    private fun samplePagedReviewsDto() = PagedReviewsDto(
        reviews = listOf(sampleReviewDto()),
        page = 0,
        size = 20,
        totalCount = 1,
        totalPages = 1,
        hasNext = false,
        hasPrevious = false,
        sort = "NEWEST",
        filters = ReviewFiltersDto(minRating = null, withTextOnly = false),
    )

    // --- POST /api/v1/app/bookings/{bookingId}/review ---

    @Test
    fun `POST review returns 201`() {
        whenever(reviewService.createReview(any(), eq(bookingId), any())).thenReturn(sampleReviewDto())

        mockMvc.perform(
            post("/api/v1/app/bookings/$bookingId/review")
                .with(mockUser(Role.CLIENT))
                .contentType(MediaType.APPLICATION_JSON)
                .content("""{"rating":5,"text":"Great service!"}""")
        )
            .andExpect(status().isCreated)
            .andExpect(jsonPath("$.success").value(true))
            .andExpect(jsonPath("$.data.rating").value(5))
            .andExpect(jsonPath("$.data.text").value("Great service!"))
    }

    @Test
    fun `POST review returns 409 when review already exists`() {
        whenever(reviewService.createReview(any(), eq(bookingId), any()))
            .thenThrow(BusinessRuleException("Review already exists"))

        mockMvc.perform(
            post("/api/v1/app/bookings/$bookingId/review")
                .with(mockUser(Role.CLIENT))
                .contentType(MediaType.APPLICATION_JSON)
                .content("""{"rating":4}""")
        )
            .andExpect(status().isConflict)
            .andExpect(jsonPath("$.error").value("Review already exists"))
    }

    @Test
    fun `POST review returns 404 when booking not found`() {
        whenever(reviewService.createReview(any(), eq(bookingId), any()))
            .thenThrow(NotFoundException("Booking not found"))

        mockMvc.perform(
            post("/api/v1/app/bookings/$bookingId/review")
                .with(mockUser(Role.CLIENT))
                .contentType(MediaType.APPLICATION_JSON)
                .content("""{"rating":3}""")
        )
            .andExpect(status().isNotFound)
            .andExpect(jsonPath("$.error").value("Booking not found"))
    }

    // --- GET /api/v1/public/masters/{masterId}/reviews ---

    @Test
    fun `GET reviews returns paginated result`() {
        whenever(reviewService.getReviewsForMasterPaginated(eq(masterId), eq(0), eq(20), isNull(), eq(false), eq(ReviewSort.NEWEST)))
            .thenReturn(samplePagedReviewsDto())

        mockMvc.perform(get("/api/v1/public/masters/$masterId/reviews"))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.success").value(true))
            .andExpect(jsonPath("$.data.reviews[0].rating").value(5))
            .andExpect(jsonPath("$.data.reviews[0].clientName").value("Test Client"))
            .andExpect(jsonPath("$.data.totalCount").value(1))
            .andExpect(jsonPath("$.data.sort").value("NEWEST"))
    }

    @Test
    fun `GET reviews with filters`() {
        val filtered = samplePagedReviewsDto().copy(
            filters = ReviewFiltersDto(minRating = 4, withTextOnly = true),
            sort = "HIGHEST",
        )
        whenever(reviewService.getReviewsForMasterPaginated(eq(masterId), eq(0), eq(10), eq(4), eq(true), eq(ReviewSort.HIGHEST)))
            .thenReturn(filtered)

        mockMvc.perform(
            get("/api/v1/public/masters/$masterId/reviews")
                .param("size", "10")
                .param("minRating", "4")
                .param("withTextOnly", "true")
                .param("sort", "HIGHEST")
        )
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.data.sort").value("HIGHEST"))
            .andExpect(jsonPath("$.data.filters.minRating").value(4))
            .andExpect(jsonPath("$.data.filters.withTextOnly").value(true))
    }

    // --- GET /api/v1/public/masters/{masterId}/reviews/summary ---

    @Test
    fun `GET review summary returns stats`() {
        val summary = ReviewSummaryDto(
            averageRating = 4.5,
            totalCount = 10,
            distribution = (1..5).map { RatingCount(it, 2) },
            replyRate = 0.6,
            withTextCount = 8,
        )
        whenever(reviewService.getReviewSummary(masterId)).thenReturn(summary)

        mockMvc.perform(get("/api/v1/public/masters/$masterId/reviews/summary"))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.data.averageRating").value(4.5))
            .andExpect(jsonPath("$.data.totalCount").value(10))
            .andExpect(jsonPath("$.data.replyRate").value(0.6))
            .andExpect(jsonPath("$.data.distribution[0].rating").value(1))
    }

    // --- POST /api/v1/app/masters/me/reviews/{reviewId}/reply ---

    @Test
    fun `POST reply returns 200`() {
        val replied = sampleReviewDto().copy(
            masterReply = "Thank you!",
            masterReplyAt = Instant.parse("2025-06-01T13:00:00Z"),
        )
        whenever(reviewService.replyToReview(any(), eq(reviewId), any())).thenReturn(replied)

        mockMvc.perform(
            post("/api/v1/app/masters/me/reviews/$reviewId/reply")
                .with(mockUser(Role.MASTER))
                .contentType(MediaType.APPLICATION_JSON)
                .content("""{"text":"Thank you!"}""")
        )
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.success").value(true))
            .andExpect(jsonPath("$.data.masterReply").value("Thank you!"))
    }

    @Test
    fun `POST reply returns 409 when reply exists`() {
        whenever(reviewService.replyToReview(any(), eq(reviewId), any()))
            .thenThrow(BusinessRuleException("Reply already exists"))

        mockMvc.perform(
            post("/api/v1/app/masters/me/reviews/$reviewId/reply")
                .with(mockUser(Role.MASTER))
                .contentType(MediaType.APPLICATION_JSON)
                .content("""{"text":"Hi"}""")
        )
            .andExpect(status().isConflict)
            .andExpect(jsonPath("$.error").value("Reply already exists"))
    }

    // --- PUT /api/v1/app/masters/me/reviews/{reviewId}/reply ---

    @Test
    fun `PUT reply edit returns 200`() {
        val edited = sampleReviewDto().copy(
            masterReply = "Updated reply",
            masterReplyAt = Instant.parse("2025-06-01T13:00:00Z"),
            masterReplyEditedAt = Instant.parse("2025-06-01T14:00:00Z"),
        )
        whenever(reviewService.editReply(any(), eq(reviewId), any())).thenReturn(edited)

        mockMvc.perform(
            put("/api/v1/app/masters/me/reviews/$reviewId/reply")
                .with(mockUser(Role.MASTER))
                .contentType(MediaType.APPLICATION_JSON)
                .content("""{"text":"Updated reply"}""")
        )
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.data.masterReply").value("Updated reply"))
            .andExpect(jsonPath("$.data.masterReplyEditedAt").exists())
    }

    @Test
    fun `PUT reply edit returns 409 when window expired`() {
        whenever(reviewService.editReply(any(), eq(reviewId), any()))
            .thenThrow(BusinessRuleException("Время редактирования истекло (24ч)"))

        mockMvc.perform(
            put("/api/v1/app/masters/me/reviews/$reviewId/reply")
                .with(mockUser(Role.MASTER))
                .contentType(MediaType.APPLICATION_JSON)
                .content("""{"text":"Edit attempt"}""")
        )
            .andExpect(status().isConflict)
    }

    // --- GET /api/v1/app/masters/me/reviews ---

    @Test
    fun `GET my reviews returns paginated list`() {
        whenever(reviewService.getReviewsForCurrentMaster(any(), eq(0), eq(20)))
            .thenReturn(listOf(sampleReviewDto()))

        mockMvc.perform(
            get("/api/v1/app/masters/me/reviews")
                .with(mockUser(Role.MASTER))
        )
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.success").value(true))
            .andExpect(jsonPath("$.data[0].id").value(reviewId.toString()))
    }
}
