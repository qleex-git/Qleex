package com.qleex.masters

import com.qleex.bookings.BookingService
import com.qleex.bookings.dto.SlotDto
import com.qleex.common.exception.NotFoundException
import com.qleex.masters.dto.*
import com.qleex.masters.enums.MasterSort
import com.qleex.TestSecurityArgumentResolver
import com.qleex.mockUser
import com.qleex.security.JwtAuthFilter
import com.qleex.security.JwtService
import org.springframework.context.annotation.Import
import com.qleex.users.enums.Role
import org.junit.jupiter.api.Test
import org.mockito.kotlin.*
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest
import org.springframework.http.MediaType
import org.springframework.test.context.bean.override.mockito.MockitoBean
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.*
import java.time.Instant
import java.util.UUID

@WebMvcTest(MasterController::class)
@AutoConfigureMockMvc(addFilters = false)
@Import(TestSecurityArgumentResolver::class)
class MasterControllerTest {

    @Autowired lateinit var mockMvc: MockMvc

    @MockitoBean lateinit var masterProfileService: MasterProfileService
    @MockitoBean lateinit var bookingService: BookingService
    @MockitoBean lateinit var paymentService: com.qleex.payments.PaymentService
    @MockitoBean lateinit var subscriptionService: com.qleex.subscriptions.SubscriptionService
    @MockitoBean lateinit var jwtService: JwtService
    @MockitoBean lateinit var jwtAuthFilter: JwtAuthFilter

    private val masterId = UUID.fromString("00000000-0000-0000-0000-000000000010")
    private val serviceId = UUID.fromString("00000000-0000-0000-0000-000000000020")
    private val userId = UUID.fromString("00000000-0000-0000-0000-000000000001")

    private fun sampleProfileDto() = MasterProfileDto(
        id = masterId, userId = userId, displayName = "Master", avatarUrl = null,
        bio = "Bio", city = "Moscow", isActive = true, cancellationWindowHours = 24,
        timezone = "Europe/Moscow",
        services = emptyList(), schedule = emptyList(), portfolio = emptyList(),
        averageRating = null, reviewCount = 0, isPremium = false,
        createdAt = Instant.parse("2025-01-01T00:00:00Z"),
    )

    private fun sampleSummaryDto() = MasterProfileSummaryDto(
        id = masterId, displayName = "Master", avatarUrl = null, bio = "Bio",
        city = "Moscow", services = emptyList(),
        averageRating = null, reviewCount = 0, isPremium = false,
        isFeatured = false, salonId = null, salonName = null,
    )

    // --- Public endpoints ---

    @Test
    fun `GET public masters returns list`() {
        whenever(masterProfileService.listMasters(null, null, null, MasterSort.DEFAULT))
            .thenReturn(listOf(sampleSummaryDto()))

        mockMvc.perform(get("/api/v1/public/masters"))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.success").value(true))
            .andExpect(jsonPath("$.data[0].displayName").value("Master"))
    }

    @Test
    fun `GET public masters with city filter`() {
        whenever(masterProfileService.listMasters("Moscow", null, null, MasterSort.DEFAULT))
            .thenReturn(listOf(sampleSummaryDto()))

        mockMvc.perform(get("/api/v1/public/masters").param("city", "Moscow"))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.data").isArray)
    }

    @Test
    fun `GET public masters with search query`() {
        whenever(masterProfileService.listMasters(null, null, "маник", MasterSort.DEFAULT))
            .thenReturn(listOf(sampleSummaryDto()))

        mockMvc.perform(get("/api/v1/public/masters").param("q", "маник"))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.data").isArray)
    }

    @Test
    fun `GET public masters with sort by rating`() {
        whenever(masterProfileService.listMasters(null, null, null, MasterSort.RATING))
            .thenReturn(listOf(sampleSummaryDto()))

        mockMvc.perform(get("/api/v1/public/masters").param("sort", "RATING"))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.data").isArray)
    }

    @Test
    fun `GET public masters with all params`() {
        val salonId = UUID.fromString("00000000-0000-0000-0000-000000000030")
        whenever(masterProfileService.listMasters("Moscow", salonId, "cut", MasterSort.POPULAR))
            .thenReturn(listOf(sampleSummaryDto()))

        mockMvc.perform(
            get("/api/v1/public/masters")
                .param("city", "Moscow")
                .param("salonId", salonId.toString())
                .param("q", "cut")
                .param("sort", "POPULAR")
        )
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.data").isArray)
    }

    @Test
    fun `GET public master by id returns profile`() {
        whenever(masterProfileService.getMasterProfile(masterId)).thenReturn(sampleProfileDto())

        mockMvc.perform(get("/api/v1/public/masters/$masterId"))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.data.displayName").value("Master"))
            .andExpect(jsonPath("$.data.active").value(true))
            .andExpect(jsonPath("$.data.premium").value(false))
    }

    @Test
    fun `GET public master by id returns 404 when not found`() {
        whenever(masterProfileService.getMasterProfile(masterId)).thenThrow(NotFoundException("Master not found"))

        mockMvc.perform(get("/api/v1/public/masters/$masterId"))
            .andExpect(status().isNotFound)
            .andExpect(jsonPath("$.error").value("Master not found"))
    }

    @Test
    fun `GET public slots returns available slots`() {
        val slots = listOf(
            SlotDto(Instant.parse("2025-06-02T10:00:00Z"), Instant.parse("2025-06-02T11:00:00Z")),
        )
        whenever(bookingService.getAvailableSlots(eq(masterId), any(), eq(serviceId))).thenReturn(slots)

        mockMvc.perform(
            get("/api/v1/public/masters/$masterId/slots")
                .param("date", "2025-06-02")
                .param("serviceId", serviceId.toString())
        )
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.data[0].startsAt").exists())
    }

    // --- Master self-management ---

    @Test
    fun `GET my profile returns profile`() {
        whenever(masterProfileService.getMyProfile(any())).thenReturn(sampleProfileDto())

        mockMvc.perform(get("/api/v1/app/masters/me").with(mockUser(Role.MASTER)))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.data.displayName").value("Master"))
    }

    @Test
    fun `POST create profile returns 201`() {
        whenever(masterProfileService.createProfile(any(), any())).thenReturn(sampleProfileDto())

        mockMvc.perform(
            post("/api/v1/app/masters/me")
                .with(mockUser(Role.MASTER))
                .contentType(MediaType.APPLICATION_JSON)
                .content("""{"displayName":"New Master","city":"SPB"}""")
        )
            .andExpect(status().isCreated)
            .andExpect(jsonPath("$.success").value(true))
    }

    @Test
    fun `POST create profile returns 400 for blank displayName`() {
        mockMvc.perform(
            post("/api/v1/app/masters/me")
                .with(mockUser(Role.MASTER))
                .contentType(MediaType.APPLICATION_JSON)
                .content("""{"displayName":"","city":"SPB"}""")
        )
            .andExpect(status().isBadRequest)
    }

    @Test
    fun `PUT update profile returns 200`() {
        whenever(masterProfileService.updateProfile(any(), any())).thenReturn(sampleProfileDto())

        mockMvc.perform(
            put("/api/v1/app/masters/me")
                .with(mockUser(Role.MASTER))
                .contentType(MediaType.APPLICATION_JSON)
                .content("""{"displayName":"Updated","city":"Moscow"}""")
        )
            .andExpect(status().isOk)
    }

    @Test
    fun `POST add service returns 201`() {
        val serviceDto = MasterServiceDto(id = serviceId, title = "Cut", price = 2000, durationMinutes = 60, isActive = true)
        whenever(masterProfileService.addService(any(), any())).thenReturn(serviceDto)

        mockMvc.perform(
            post("/api/v1/app/masters/me/services")
                .with(mockUser(Role.MASTER))
                .contentType(MediaType.APPLICATION_JSON)
                .content("""{"title":"Cut","price":2000,"durationMinutes":60}""")
        )
            .andExpect(status().isCreated)
            .andExpect(jsonPath("$.data.title").value("Cut"))
            .andExpect(jsonPath("$.data.active").value(true))
    }

    @Test
    fun `DELETE service returns 200`() {
        mockMvc.perform(
            delete("/api/v1/app/masters/me/services/$serviceId")
                .with(mockUser(Role.MASTER))
        )
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.success").value(true))

        verify(masterProfileService).deleteService(any(), eq(serviceId))
    }

    @Test
    fun `POST add portfolio photo returns 201`() {
        val photoDto = PortfolioPhotoDto(id = UUID.randomUUID(), url = "https://example.com/photo.jpg", thumbnailUrl = null, mediumUrl = null, sortOrder = 0, moderationStatus = "APPROVED")
        whenever(masterProfileService.addPortfolioPhoto(any(), any())).thenReturn(photoDto)

        mockMvc.perform(
            post("/api/v1/app/masters/me/portfolio")
                .with(mockUser(Role.MASTER))
                .contentType(MediaType.APPLICATION_JSON)
                .content("""{"url":"https://example.com/photo.jpg","sortOrder":0}""")
        )
            .andExpect(status().isCreated)
            .andExpect(jsonPath("$.data.url").value("https://example.com/photo.jpg"))
    }

    // --- I25-C: Guard tests ---

    @Test
    fun `POST create profile with CLIENT role returns 403`() {
        mockMvc.perform(
            post("/api/v1/app/masters/me")
                .with(mockUser(Role.CLIENT))
                .contentType(MediaType.APPLICATION_JSON)
                .content("""{"displayName":"Should Fail","city":"Moscow"}""")
        )
            .andExpect(status().isForbidden)
    }
}
