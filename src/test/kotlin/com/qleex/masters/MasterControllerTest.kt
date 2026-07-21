package com.qleex.masters

import com.qleex.TestSecurityArgumentResolver
import com.qleex.bookings.SlotAvailabilityService
import com.qleex.bookings.dto.SlotDto
import com.qleex.bookings.enums.SlotType
import com.qleex.common.exception.BusinessRuleException
import com.qleex.common.exception.NotFoundException
import com.qleex.common.response.ErrorCode
import com.qleex.masters.dto.*
import com.qleex.masters.entity.MasterProfile
import com.qleex.mockUser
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
import java.time.Clock
import java.time.Instant
import java.util.UUID

@WebMvcTest(MasterController::class)
@AutoConfigureMockMvc(addFilters = false)
@Import(TestSecurityArgumentResolver::class)
class MasterControllerTest {

    @Autowired lateinit var mockMvc: MockMvc

    @MockitoBean lateinit var masterProfileService: MasterProfileService

    @MockitoBean lateinit var masterCatalogService: MasterCatalogService

    @MockitoBean lateinit var masterServiceCrudService: MasterServiceCrudService

    @MockitoBean lateinit var masterPortfolioService: MasterPortfolioService

    @MockitoBean lateinit var masterScheduleCommandService: MasterScheduleCommandService

    @MockitoBean lateinit var masterAvailabilityQueryService: MasterAvailabilityQueryService

    @MockitoBean lateinit var masterTaxStatusService: MasterTaxStatusService

    @MockitoBean lateinit var slotAvailabilityService: SlotAvailabilityService

    @MockitoBean lateinit var nextSlotService: com.qleex.bookings.NextSlotService

    @MockitoBean lateinit var anyMasterSlotService: com.qleex.bookings.AnyMasterSlotService

    @MockitoBean lateinit var paymentQueryService: com.qleex.payments.PaymentQueryService

    @MockitoBean lateinit var csvExportService: com.qleex.payments.CsvExportService

    @MockitoBean lateinit var favoriteService: com.qleex.favorites.FavoriteService

    @MockitoBean lateinit var qrCodeService: QrCodeService

    @MockitoBean lateinit var masterProfileLifecycleService: MasterProfileLifecycleService

    @MockitoBean lateinit var jwtService: JwtService

    @MockitoBean lateinit var jwtAuthFilter: JwtAuthFilter

    @MockitoBean lateinit var rateLimitFilter: RateLimitFilter
    @MockitoBean lateinit var staffIpAllowlistFilter: com.qleex.security.StaffIpAllowlistFilter

    @MockitoBean lateinit var clock: Clock

    private val masterId = UUID.fromString("00000000-0000-0000-0000-000000000010")
    private val serviceId = UUID.fromString("00000000-0000-0000-0000-000000000020")
    private val userId = UUID.fromString("00000000-0000-0000-0000-000000000001")

    private fun sampleProfileDto(slug: String? = "master-slug") = MasterProfileDto(
        id = masterId, userId = userId, displayName = "Master", avatarUrl = null,
        bio = "Bio", city = "Moscow", isActive = true, cancellationWindowHours = 24,
        timezone = "Europe/Moscow",
        services = emptyList(), schedule = emptyList(), portfolio = emptyList(),
        averageRating = null, reviewCount = 0,
        slug = slug,
        createdAt = Instant.parse("2025-01-01T00:00:00Z"),
        badges = emptyList(),
    )

    private fun sampleSummaryDto() = MasterProfileSummaryDto(
        id = masterId, displayName = "Master", avatarUrl = null, bio = "Bio",
        city = "Moscow", services = emptyList(),
        averageRating = null, reviewCount = 0,
        isFeatured = false, slug = "master-slug", salonId = null, salonName = null,
        badges = emptyList(),
    )

    // --- Public endpoints ---

    @Test
    fun `GET public masters returns list`() {
        whenever(masterCatalogService.listMasters(any(), anyOrNull())).thenReturn(listOf(sampleSummaryDto()))

        mockMvc.perform(get("/api/v1/public/masters"))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.success").value(true))
            .andExpect(jsonPath("$.data[0].displayName").value("Master"))
    }

    @Test
    fun `GET public masters with city filter`() {
        whenever(masterCatalogService.listMasters(any(), anyOrNull())).thenReturn(listOf(sampleSummaryDto()))

        mockMvc.perform(get("/api/v1/public/masters").param("city", "Moscow"))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.data").isArray)
    }

    @Test
    fun `GET public masters with search query`() {
        whenever(masterCatalogService.listMasters(any(), anyOrNull())).thenReturn(listOf(sampleSummaryDto()))

        mockMvc.perform(get("/api/v1/public/masters").param("q", "маник"))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.data").isArray)
    }

    @Test
    fun `GET public masters with sort by rating`() {
        whenever(masterCatalogService.listMasters(any(), anyOrNull())).thenReturn(listOf(sampleSummaryDto()))

        mockMvc.perform(get("/api/v1/public/masters").param("sort", "RATING"))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.data").isArray)
    }

    @Test
    fun `GET public masters with all params`() {
        val salonId = UUID.fromString("00000000-0000-0000-0000-000000000030")
        whenever(masterCatalogService.listMasters(any(), anyOrNull())).thenReturn(listOf(sampleSummaryDto()))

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
        whenever(masterCatalogService.getMasterProfile(masterId)).thenReturn(sampleProfileDto())

        mockMvc.perform(get("/api/v1/public/masters/$masterId"))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.data.displayName").value("Master"))
            .andExpect(jsonPath("$.data.active").value(true))
    }

    @Test
    fun `GET public master by id returns 404 when not found`() {
        whenever(masterCatalogService.getMasterProfile(masterId)).thenThrow(NotFoundException("Master not found"))

        mockMvc.perform(get("/api/v1/public/masters/$masterId"))
            .andExpect(status().isNotFound)
            .andExpect(jsonPath("$.error").value("Master not found"))
    }

    @Test
    fun `GET public slots returns available slots`() {
        val slots = listOf(
            SlotDto(Instant.parse("2025-06-02T10:00:00Z"), Instant.parse("2025-06-02T11:00:00Z")),
        )
        whenever(slotAvailabilityService.getAvailableSlots(eq(masterId), any(), eq(listOf(serviceId)), anyOrNull())).thenReturn(slots)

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

    // --- «шаг записи»: targeted PUT /api/v1/app/masters/me/slot-step ---

    @Test
    fun `PUT slot-step returns 200 and passes the step through`() {
        whenever(masterProfileService.updateSlotStepMinutes(any(), eq(30), anyOrNull()))
            .thenReturn(sampleProfileDto().copy(slotStepMinutes = 30))

        mockMvc.perform(
            put("/api/v1/app/masters/me/slot-step")
                .with(mockUser(Role.MASTER))
                .contentType(MediaType.APPLICATION_JSON)
                .content("""{"slotStepMinutes":30}""")
        )
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.success").value(true))
            .andExpect(jsonPath("$.data.slotStepMinutes").value(30))

        verify(masterProfileService).updateSlotStepMinutes(any(), eq(30), anyOrNull())
    }

    // --- «тип слотов» rides the same endpoint (optional, preserve-on-omit) ---

    @Test
    fun `PUT slot-step carries slotType when present and null when omitted`() {
        whenever(masterProfileService.updateSlotStepMinutes(any(), eq(30), anyOrNull()))
            .thenReturn(sampleProfileDto().copy(slotStepMinutes = 30, slotType = SlotType.PACKED))

        mockMvc.perform(
            put("/api/v1/app/masters/me/slot-step")
                .with(mockUser(Role.MASTER))
                .contentType(MediaType.APPLICATION_JSON)
                .content("""{"slotStepMinutes":30,"slotType":"PACKED"}""")
        )
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.data.slotType").value("PACKED"))

        verify(masterProfileService).updateSlotStepMinutes(any(), eq(30), eq(SlotType.PACKED))

        // Backward compatibility: the body shipped before the type existed still
        // validates and reaches the service with a null type → "preserve as is".
        mockMvc.perform(
            put("/api/v1/app/masters/me/slot-step")
                .with(mockUser(Role.MASTER))
                .contentType(MediaType.APPLICATION_JSON)
                .content("""{"slotStepMinutes":30}""")
        )
            .andExpect(status().isOk)

        verify(masterProfileService).updateSlotStepMinutes(any(), eq(30), eq(null))
    }

    @Test
    fun `PUT slot-step returns 400 for an unknown slotType`() {
        mockMvc.perform(
            put("/api/v1/app/masters/me/slot-step")
                .with(mockUser(Role.MASTER))
                .contentType(MediaType.APPLICATION_JSON)
                .content("""{"slotStepMinutes":30,"slotType":"SPREAD"}""")
        )
            .andExpect(status().isBadRequest)

        verify(masterProfileService, never()).updateSlotStepMinutes(any(), any(), anyOrNull())
    }

    @Test
    fun `PUT slot-step returns 400 for a value outside the allowed set`() {
        mockMvc.perform(
            put("/api/v1/app/masters/me/slot-step")
                .with(mockUser(Role.MASTER))
                .contentType(MediaType.APPLICATION_JSON)
                .content("""{"slotStepMinutes":7}""")
        )
            .andExpect(status().isBadRequest)
            .andExpect(jsonPath("$.errorCode").value(ErrorCode.VALIDATION_ERROR.name))

        verify(masterProfileService, never()).updateSlotStepMinutes(any(), any(), anyOrNull())
    }

    @Test
    fun `PUT slot-step returns 400 when the field is null or omitted`() {
        // Unlike the full-replace PUT (preserve-on-omit), this endpoint exists ONLY to set
        // the step — an absent value must be rejected, never silently ignored.
        mockMvc.perform(
            put("/api/v1/app/masters/me/slot-step")
                .with(mockUser(Role.MASTER))
                .contentType(MediaType.APPLICATION_JSON)
                .content("""{"slotStepMinutes":null}""")
        )
            .andExpect(status().isBadRequest)
            .andExpect(jsonPath("$.errorCode").value(ErrorCode.VALIDATION_ERROR.name))

        mockMvc.perform(
            put("/api/v1/app/masters/me/slot-step")
                .with(mockUser(Role.MASTER))
                .contentType(MediaType.APPLICATION_JSON)
                .content("""{}""")
        )
            .andExpect(status().isBadRequest)
            .andExpect(jsonPath("$.errorCode").value(ErrorCode.VALIDATION_ERROR.name))

        verify(masterProfileService, never()).updateSlotStepMinutes(any(), any(), anyOrNull())
    }

    @Test
    fun `POST add service returns 201`() {
        val serviceDto = MasterServiceDto(id = serviceId, title = "Cut", price = 2000, durationMinutes = 60, isActive = true)
        whenever(masterServiceCrudService.addService(any(), any())).thenReturn(serviceDto)

        mockMvc.perform(
            post("/api/v1/app/masters/me/services")
                .with(mockUser(Role.MASTER))
                .contentType(MediaType.APPLICATION_JSON)
                .content("""{"title":"Cut","price":2000,"durationMinutes":60,"autoConfirm":false}""")
        )
            .andExpect(status().isCreated)
            .andExpect(jsonPath("$.data.title").value("Cut"))
            .andExpect(jsonPath("$.data.active").value(true))
            .andExpect(jsonPath("$.data.autoConfirm").value(false))
    }

    @Test
    fun `DELETE service returns 200`() {
        mockMvc.perform(
            delete("/api/v1/app/masters/me/services/$serviceId")
                .with(mockUser(Role.MASTER))
        )
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.success").value(true))

        verify(masterServiceCrudService).deleteService(any(), eq(serviceId), eq(false))
    }

    @Test
    fun `POST add portfolio photo returns 201`() {
        val photoDto = PortfolioPhotoDto(id = UUID.randomUUID(), url = "https://cdn.qleex.com/portfolio/photo.jpg", thumbnailUrl = null, mediumUrl = null, sortOrder = 0, moderationStatus = "APPROVED")
        whenever(masterPortfolioService.addPortfolioPhoto(any(), any())).thenReturn(photoDto)

        mockMvc.perform(
            post("/api/v1/app/masters/me/portfolio")
                .with(mockUser(Role.MASTER))
                .contentType(MediaType.APPLICATION_JSON)
                .content("""{"url":"https://cdn.qleex.com/portfolio/photo.jpg","sortOrder":0}""")
        )
            .andExpect(status().isCreated)
            .andExpect(jsonPath("$.data.url").value("https://cdn.qleex.com/portfolio/photo.jpg"))
    }

    // --- Slug endpoints ---

    @Test
    fun `GET by-slug returns 200 with profile`() {
        whenever(masterCatalogService.getBySlug("anna-nails"))
            .thenReturn(MasterCatalogService.SlugLookupResult.Found(sampleProfileDto("anna-nails")))

        mockMvc.perform(get("/api/v1/public/masters/by-slug/anna-nails"))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.data.displayName").value("Master"))
            .andExpect(jsonPath("$.data.slug").value("anna-nails"))
    }

    @Test
    fun `GET by-slug old slug returns 301 with Location header`() {
        whenever(masterCatalogService.getBySlug("old-slug"))
            .thenReturn(MasterCatalogService.SlugLookupResult.Redirect("new-slug"))

        mockMvc.perform(get("/api/v1/public/masters/by-slug/old-slug"))
            .andExpect(status().isMovedPermanently)
            .andExpect(header().string("Location", "/api/v1/public/masters/by-slug/new-slug"))
    }

    @Test
    fun `GET by-slug not found returns 404`() {
        whenever(masterCatalogService.getBySlug("nonexistent"))
            .thenThrow(NotFoundException("Master not found"))

        mockMvc.perform(get("/api/v1/public/masters/by-slug/nonexistent"))
            .andExpect(status().isNotFound)
    }

    @Test
    fun `PUT slug updates slug`() {
        whenever(masterProfileService.updateSlug(any(), eq("new-slug")))
            .thenReturn(sampleProfileDto("new-slug"))

        mockMvc.perform(
            put("/api/v1/app/masters/me/slug")
                .with(mockUser(Role.MASTER))
                .contentType(MediaType.APPLICATION_JSON)
                .content("""{"slug":"new-slug"}""")
        )
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.data.slug").value("new-slug"))
    }

    @Test
    fun `PUT slug invalid returns 409`() {
        whenever(masterProfileService.updateSlug(any(), eq("taken")))
            .thenThrow(BusinessRuleException("This slug is already taken", ErrorCode.SLUG_TAKEN))

        mockMvc.perform(
            put("/api/v1/app/masters/me/slug")
                .with(mockUser(Role.MASTER))
                .contentType(MediaType.APPLICATION_JSON)
                .content("""{"slug":"taken"}""")
        )
            .andExpect(status().isConflict)
    }

    @Test
    fun `GET slug check returns availability with normalized`() {
        val profile = MasterProfile(
            user = com.qleex.testUser(id = userId, role = Role.MASTER),
            displayName = "Master", city = "Moscow",
        )
        val field = MasterProfile::class.java.getDeclaredField("id")
        field.isAccessible = true
        field.set(profile, masterId)
        whenever(masterProfileService.getMasterProfileByUser(any())).thenReturn(profile)
        whenever(masterProfileService.checkSlugAvailability("Anna Nails", masterId))
            .thenReturn(SlugCheckDto(available = false, suggestion = "anna-nails-1", normalized = "anna-nails"))

        mockMvc.perform(
            get("/api/v1/app/masters/me/slug/check")
                .with(mockUser(Role.MASTER))
                .param("slug", "Anna Nails")
        )
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.data.available").value(false))
            .andExpect(jsonPath("$.data.suggestion").value("anna-nails-1"))
            .andExpect(jsonPath("$.data.normalized").value("anna-nails"))
    }

    @Test
    fun `GET slug check available returns no suggestion`() {
        val profile = MasterProfile(
            user = com.qleex.testUser(id = userId, role = Role.MASTER),
            displayName = "Master", city = "Moscow",
        )
        val field = MasterProfile::class.java.getDeclaredField("id")
        field.isAccessible = true
        field.set(profile, masterId)
        whenever(masterProfileService.getMasterProfileByUser(any())).thenReturn(profile)
        whenever(masterProfileService.checkSlugAvailability("free-slug", masterId))
            .thenReturn(SlugCheckDto(available = true, suggestion = null, normalized = "free-slug"))

        mockMvc.perform(
            get("/api/v1/app/masters/me/slug/check")
                .with(mockUser(Role.MASTER))
                .param("slug", "free-slug")
        )
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.data.available").value(true))
            .andExpect(jsonPath("$.data.suggestion").doesNotExist())
    }

    @Test
    fun `GET earnings with from after to returns 400`() {
        mockMvc.perform(
            get("/api/v1/app/masters/me/earnings")
                .with(mockUser(Role.MASTER))
                .param("from", "2025-06-10")
                .param("to", "2025-06-01")
        )
            .andExpect(status().isBadRequest)
    }

    @Test
    fun `GET earnings daily with from after to returns 400`() {
        mockMvc.perform(
            get("/api/v1/app/masters/me/earnings/daily")
                .with(mockUser(Role.MASTER))
                .param("from", "2025-06-10")
                .param("to", "2025-06-01")
        )
            .andExpect(status().isBadRequest)
    }

    @Test
    fun `GET earnings daily with period exceeding 365 days returns 400`() {
        mockMvc.perform(
            get("/api/v1/app/masters/me/earnings/daily")
                .with(mockUser(Role.MASTER))
                .param("from", "2024-01-01")
                .param("to", "2025-06-01")
        )
            .andExpect(status().isBadRequest)
    }

    // --- I25-C: Guard tests ---

    @Test
    fun `GET public masters with category filter`() {
        whenever(masterCatalogService.listMasters(any(), anyOrNull())).thenReturn(listOf(sampleSummaryDto()))

        mockMvc.perform(get("/api/v1/public/masters").param("category", "HAIRCUTS"))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.data").isArray)
    }

    @Test
    fun `GET public masters with invalid category returns 400`() {
        mockMvc.perform(get("/api/v1/public/masters").param("category", "INVALID_CATEGORY"))
            .andExpect(status().isBadRequest)
    }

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
