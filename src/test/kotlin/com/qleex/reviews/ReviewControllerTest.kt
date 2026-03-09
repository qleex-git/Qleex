package com.qleex.reviews

import com.qleex.TestSecurityArgumentResolver
import com.qleex.common.exception.BusinessRuleException
import com.qleex.common.exception.NotFoundException
import com.qleex.mockUser
import com.qleex.reviews.dto.ReviewDto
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
    @MockitoBean lateinit var jwtService: JwtService
    @MockitoBean lateinit var jwtAuthFilter: JwtAuthFilter
    @MockitoBean lateinit var rateLimitFilter: RateLimitFilter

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
    fun `GET reviews returns list`() {
        whenever(reviewService.getReviewsForMaster(masterId)).thenReturn(listOf(sampleReviewDto()))

        mockMvc.perform(get("/api/v1/public/masters/$masterId/reviews"))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.success").value(true))
            .andExpect(jsonPath("$.data[0].rating").value(5))
            .andExpect(jsonPath("$.data[0].clientName").value("Test Client"))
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
