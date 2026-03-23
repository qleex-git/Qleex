package com.qleex.admin

import com.qleex.admin.dto.*
import com.qleex.audit.AdminAuditService
import com.qleex.audit.AuditEvent
import com.qleex.audit.AuditRepository
import com.qleex.bookings.BookingService
import com.qleex.bookings.dto.BookingDto
import com.qleex.bookings.entity.Booking
import com.qleex.bookings.enums.BookingStatus
import com.qleex.bookings.repository.BookingRepository
import com.qleex.common.exception.BusinessRuleException
import com.qleex.common.exception.NotFoundException
import com.qleex.common.response.ErrorCode
import com.qleex.masters.dto.MasterServiceDto
import com.qleex.masters.entity.MasterPortfolioPhoto
import com.qleex.masters.entity.MasterProfile
import com.qleex.masters.entity.MasterService
import com.qleex.masters.enums.ModerationStatus
import com.qleex.masters.enums.ServiceCategory
import com.qleex.masters.repository.MasterPortfolioPhotoRepository
import com.qleex.masters.repository.MasterProfileRepository
import com.qleex.TestSecurityArgumentResolver
import com.qleex.mockUser
import com.qleex.payments.enums.PaymentMode
import com.qleex.security.JwtAuthFilter
import com.qleex.security.JwtService
import com.qleex.security.RateLimitFilter
import com.qleex.testUser
import com.qleex.users.entity.User
import com.qleex.users.entity.UserAuthIdentity
import com.qleex.users.enums.AuthProvider
import com.qleex.users.enums.Role
import com.qleex.users.repository.UserAuthIdentityRepository
import com.qleex.users.repository.UserRepository
import org.junit.jupiter.api.Test
import org.mockito.kotlin.*
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest
import org.springframework.context.annotation.Import
import org.springframework.data.domain.PageImpl
import org.springframework.data.domain.Pageable
import org.springframework.http.MediaType
import org.springframework.test.context.bean.override.mockito.MockitoBean
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.*
import java.time.Instant
import java.util.*

@WebMvcTest(AdminController::class)
@AutoConfigureMockMvc(addFilters = false)
@Import(TestSecurityArgumentResolver::class)
class AdminControllerTest {

    @Autowired lateinit var mockMvc: MockMvc

    @MockitoBean lateinit var userRepository: UserRepository
    @MockitoBean lateinit var identityRepository: UserAuthIdentityRepository
    @MockitoBean lateinit var masterRepository: MasterProfileRepository
    @MockitoBean lateinit var bookingRepository: BookingRepository
    @MockitoBean lateinit var auditRepository: AuditRepository
    @MockitoBean lateinit var portfolioPhotoRepository: MasterPortfolioPhotoRepository
    @MockitoBean lateinit var assembler: AdminUserDtoAssembler
    @MockitoBean lateinit var adminAuditService: AdminAuditService
    @MockitoBean lateinit var serviceCategoryAdminService: ServiceCategoryAdminService
    @MockitoBean lateinit var bookingService: BookingService
    @MockitoBean lateinit var reviewService: com.qleex.reviews.ReviewService
    @MockitoBean lateinit var auditQueries: com.qleex.analytics.query.AuditQueries
    @MockitoBean lateinit var jwtService: JwtService
    @MockitoBean lateinit var jwtAuthFilter: JwtAuthFilter
    @MockitoBean lateinit var rateLimitFilter: RateLimitFilter

    private val userId = UUID.fromString("00000000-0000-0000-0000-000000000001")
    private val actorId = UUID.fromString("00000000-0000-0000-0000-000000000099")

    private fun sampleUser(): User = testUser(id = userId, role = Role.CLIENT)

    private fun sampleIdentity(user: User) = UserAuthIdentity(
        user = user, provider = AuthProvider.PHONE,
        providerUserId = "+79991234567", verified = true,
    )

    private fun sampleBooking(): Booking {
        val client = testUser()
        val master = MasterProfile(user = testUser(role = Role.MASTER), displayName = "Master", city = "Moscow")
        setId(master, UUID.fromString("00000000-0000-0000-0000-000000000010"))
        val service = MasterService(master = master, name = "Haircut", priceKopecks = 200000, durationMinutes = 60)
        setId(service, UUID.fromString("00000000-0000-0000-0000-000000000020"))
        val booking = Booking(
            client = client, master = master, service = service,
            startsAt = Instant.parse("2025-06-02T10:00:00Z"),
            endsAt = Instant.parse("2025-06-02T11:00:00Z"),
        )
        setId(booking, UUID.fromString("00000000-0000-0000-0000-000000000040"))
        return booking
    }

    private fun sampleAuditEvent(): AuditEvent {
        val event = AuditEvent(actorId = userId, action = "LOGIN", entityType = "USER", entityId = userId.toString())
        setId(event, UUID.fromString("00000000-0000-0000-0000-000000000099"))
        return event
    }

    private fun setId(entity: Any, id: UUID) {
        val field = entity::class.java.getDeclaredField("id")
        field.isAccessible = true
        field.set(entity, id)
    }

    // --- Stats ---

    @Test
    fun `GET stats returns counts`() {
        whenever(userRepository.count()).thenReturn(100)
        whenever(masterRepository.count()).thenReturn(15)
        whenever(bookingRepository.count()).thenReturn(50)
        whenever(bookingRepository.countByStatus(BookingStatus.PENDING)).thenReturn(1)

        mockMvc.perform(get("/api/v1/admin/stats").with(mockUser(role = Role.ADMIN, userId = actorId)))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.data.totalUsers").value(100))
            .andExpect(jsonPath("$.data.totalMasters").value(15))
            .andExpect(jsonPath("$.data.totalBookings").value(50))
            .andExpect(jsonPath("$.data.pendingBookings").value(1))
    }

    // --- Users ---

    @Test
    fun `GET users returns list via assembler`() {
        val user = sampleUser()
        whenever(userRepository.findAll(any<Pageable>())).thenReturn(PageImpl(listOf(user)))
        whenever(assembler.assemble(listOf(user))).thenReturn(listOf(
            AdminUserDto.from(user, listOf(sampleIdentity(user))),
        ))

        mockMvc.perform(get("/api/v1/admin/users").with(mockUser(role = Role.ADMIN, userId = actorId)))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.data[0].id").value(userId.toString()))
            .andExpect(jsonPath("$.data[0].role").value("CLIENT"))
            .andExpect(jsonPath("$.data[0].identifiers[0].value").value("+79991234567"))
    }

    @Test
    fun `GET users with negative page returns 400`() {
        mockMvc.perform(get("/api/v1/admin/users").param("page", "-1").with(mockUser(role = Role.ADMIN, userId = actorId)))
            .andExpect(status().isBadRequest)
    }

    @Test
    fun `GET users with zero size returns 400`() {
        mockMvc.perform(get("/api/v1/admin/users").param("size", "0").with(mockUser(role = Role.ADMIN, userId = actorId)))
            .andExpect(status().isBadRequest)
    }

    @Test
    fun `GET user by id returns user`() {
        val user = sampleUser()
        whenever(userRepository.findById(userId)).thenReturn(Optional.of(user))
        whenever(identityRepository.findAllByUserId(userId)).thenReturn(listOf(sampleIdentity(user)))

        mockMvc.perform(get("/api/v1/admin/users/$userId").with(mockUser(role = Role.ADMIN, userId = actorId)))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.data.id").value(userId.toString()))
            .andExpect(jsonPath("$.data.masterProfileId").doesNotExist())
            .andExpect(jsonPath("$.data.featured").doesNotExist())
    }

    @Test
    fun `GET user by id returns masterProfileId and featured for MASTER`() {
        val masterId = UUID.fromString("00000000-0000-0000-0000-000000000010")
        val user = testUser(id = userId, role = Role.MASTER)
        val master = MasterProfile(user = user, displayName = "Master", city = "Moscow")
        setId(master, masterId)
        master.isFeatured = true
        whenever(userRepository.findById(userId)).thenReturn(Optional.of(user))
        whenever(identityRepository.findAllByUserId(userId)).thenReturn(emptyList())
        whenever(masterRepository.findByUserId(userId)).thenReturn(master)

        mockMvc.perform(get("/api/v1/admin/users/$userId").with(mockUser(role = Role.ADMIN, userId = actorId)))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.data.masterProfileId").value(masterId.toString()))
            .andExpect(jsonPath("$.data.featured").value(true))
    }

    @Test
    fun `GET user by id returns 404 when not found`() {
        whenever(userRepository.findById(userId)).thenReturn(Optional.empty())

        mockMvc.perform(get("/api/v1/admin/users/$userId").with(mockUser(role = Role.ADMIN, userId = actorId)))
            .andExpect(status().isNotFound)
    }

    @Test
    fun `PATCH change role returns updated user`() {
        val user = sampleUser()
        val updatedUser = testUser(id = userId, role = Role.MASTER)
        whenever(userRepository.findById(userId)).thenReturn(Optional.of(user), Optional.of(updatedUser))
        whenever(identityRepository.findAllByUserId(userId)).thenReturn(emptyList())

        mockMvc.perform(
            patch("/api/v1/admin/users/$userId/role")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""{"role":"MASTER","reason":"Promoting to master role for testing"}""")
                .with(mockUser(role = Role.SUPER_ADMIN, userId = actorId))
        )
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.data.role").value("MASTER"))

        verify(userRepository).updateRole(userId, Role.MASTER)
    }

    @Test
    fun `PATCH change role without reason returns 400`() {
        mockMvc.perform(
            patch("/api/v1/admin/users/$userId/role")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""{"role":"MASTER","reason":""}""")
                .with(mockUser(role = Role.SUPER_ADMIN, userId = actorId))
        )
            .andExpect(status().isBadRequest)
    }

    @Test
    fun `PATCH change role - cannot change own role`() {
        val actor = testUser(id = actorId, role = Role.SUPER_ADMIN)
        whenever(userRepository.findById(actorId)).thenReturn(Optional.of(actor))

        mockMvc.perform(
            patch("/api/v1/admin/users/$actorId/role")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""{"role":"ADMIN","reason":"Self-change attempt"}""")
                .with(mockUser(role = Role.SUPER_ADMIN, userId = actorId))
        )
            .andExpect(status().isConflict)
    }

    @Test
    fun `PATCH change role - cannot demote last SUPER_ADMIN`() {
        val target = testUser(id = userId, role = Role.SUPER_ADMIN)
        whenever(userRepository.findById(userId)).thenReturn(Optional.of(target))
        whenever(userRepository.countByRole(Role.SUPER_ADMIN)).thenReturn(1)

        mockMvc.perform(
            patch("/api/v1/admin/users/$userId/role")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""{"role":"ADMIN","reason":"Demote the last super admin"}""")
                .with(mockUser(role = Role.SUPER_ADMIN, userId = actorId))
        )
            .andExpect(status().isConflict)
    }

    @Test
    fun `PATCH change status returns updated user`() {
        val user = sampleUser()
        whenever(userRepository.findById(userId)).thenReturn(Optional.of(user), Optional.of(user))
        whenever(identityRepository.findAllByUserId(userId)).thenReturn(emptyList())

        mockMvc.perform(
            patch("/api/v1/admin/users/$userId/status")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""{"status":"SUSPENDED","reason":"Violating terms of service"}""")
                .with(mockUser(role = Role.ADMIN, userId = actorId))
        )
            .andExpect(status().isOk)

        verify(userRepository).updateStatus(eq(userId), any())
    }

    @Test
    fun `PATCH change status without reason returns 400`() {
        mockMvc.perform(
            patch("/api/v1/admin/users/$userId/status")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""{"status":"SUSPENDED","reason":""}""")
                .with(mockUser(role = Role.ADMIN, userId = actorId))
        )
            .andExpect(status().isBadRequest)
    }

    // --- Platform Fee ---

    @Test
    fun `PATCH change platform fee requires reason`() {
        mockMvc.perform(
            patch("/api/v1/admin/users/$userId/platform-fee")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""{"platformFeePercent":15,"reason":""}""")
                .with(mockUser(role = Role.ADMIN, userId = actorId))
        )
            .andExpect(status().isBadRequest)
    }

    // --- Bookings ---

    @Test
    fun `GET bookings returns paginated list`() {
        whenever(bookingRepository.findAllFiltered(anyOrNull(), anyOrNull(), anyOrNull(), anyOrNull(), anyOrNull(), any()))
            .thenReturn(PageImpl(listOf(sampleBooking())))

        mockMvc.perform(get("/api/v1/admin/bookings").param("page", "0").param("size", "10")
            .with(mockUser(role = Role.ADMIN, userId = actorId)))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.data[0].masterName").value("Master"))
    }

    // --- Featured ---

    @Test
    fun `PATCH toggle featured returns updated master`() {
        val masterId = UUID.fromString("00000000-0000-0000-0000-000000000010")
        val master = MasterProfile(user = testUser(role = Role.MASTER), displayName = "Master", city = "Moscow")
        setId(master, masterId)
        whenever(masterRepository.findById(masterId)).thenReturn(Optional.of(master))
        whenever(masterRepository.save(any<MasterProfile>())).thenAnswer { it.arguments[0] }

        mockMvc.perform(
            patch("/api/v1/admin/masters/$masterId/featured")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""{"featured":true}""")
                .with(mockUser(role = Role.ADMIN, userId = actorId))
        )
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.data.masterId").value(masterId.toString()))
            .andExpect(jsonPath("$.data.featured").value(true))
    }

    @Test
    fun `PATCH toggle featured returns 404 when master not found`() {
        val masterId = UUID.fromString("00000000-0000-0000-0000-000000000010")
        whenever(masterRepository.findById(masterId)).thenReturn(Optional.empty())

        mockMvc.perform(
            patch("/api/v1/admin/masters/$masterId/featured")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""{"featured":true}""")
                .with(mockUser(role = Role.ADMIN, userId = actorId))
        )
            .andExpect(status().isNotFound)
    }

    // --- Audit ---

    @Test
    fun `GET audit returns paginated list`() {
        whenever(auditQueries.findFiltered(anyOrNull(), anyOrNull(), anyOrNull(), anyOrNull(), anyOrNull(), any(), any()))
            .thenReturn(com.qleex.analytics.query.AuditQueries.AuditPageResult(
                events = listOf(sampleAuditEvent()),
                totalElements = 1,
                page = 0,
                size = 50,
            ))

        mockMvc.perform(get("/api/v1/admin/audit").param("page", "0").param("size", "50")
            .with(mockUser(role = Role.ADMIN, userId = actorId)))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.data.items[0].action").value("LOGIN"))
    }

    // --- Portfolio ---

    private fun samplePhoto(): MasterPortfolioPhoto {
        val master = MasterProfile(user = testUser(role = Role.MASTER), displayName = "Мастер Анна", city = "Moscow")
        setId(master, UUID.fromString("00000000-0000-0000-0000-000000000010"))
        val photo = MasterPortfolioPhoto(
            master = master,
            url = "https://cdn.qleex.com/photo1.jpg",
            thumbnailUrl = "https://cdn.qleex.com/photo1_thumb.jpg",
        )
        setId(photo, UUID.fromString("00000000-0000-0000-0000-000000000050"))
        return photo
    }

    @Test
    fun `GET portfolio returns paginated list with master info`() {
        whenever(portfolioPhotoRepository.findAllWithMaster(any<Pageable>()))
            .thenReturn(PageImpl(listOf(samplePhoto())))

        mockMvc.perform(get("/api/v1/admin/portfolio").with(mockUser(role = Role.ADMIN, userId = actorId)))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.data[0].url").value("https://cdn.qleex.com/photo1.jpg"))
            .andExpect(jsonPath("$.data[0].masterDisplayName").value("Мастер Анна"))
            .andExpect(jsonPath("$.data[0].moderationStatus").value("APPROVED"))
    }

    @Test
    fun `GET portfolio with status filter returns filtered list`() {
        whenever(portfolioPhotoRepository.findAllWithMasterByModerationStatus(eq(ModerationStatus.APPROVED), any<Pageable>()))
            .thenReturn(PageImpl(listOf(samplePhoto())))

        mockMvc.perform(get("/api/v1/admin/portfolio").param("status", "APPROVED")
            .with(mockUser(role = Role.ADMIN, userId = actorId)))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.data[0].moderationStatus").value("APPROVED"))
    }

    @Test
    fun `GET portfolio empty page returns empty list`() {
        whenever(portfolioPhotoRepository.findAllWithMaster(any<Pageable>()))
            .thenReturn(PageImpl(emptyList()))

        mockMvc.perform(get("/api/v1/admin/portfolio").with(mockUser(role = Role.ADMIN, userId = actorId)))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.data").isArray)
            .andExpect(jsonPath("$.data").isEmpty)
    }

    @Test
    fun `GET portfolio with invalid status returns 400`() {
        mockMvc.perform(get("/api/v1/admin/portfolio").param("status", "BAD")
            .with(mockUser(role = Role.ADMIN, userId = actorId)))
            .andExpect(status().isBadRequest)
    }

    @Test
    fun `PATCH moderate photo changes status`() {
        val photo = samplePhoto()
        whenever(portfolioPhotoRepository.findById(photo.id!!)).thenReturn(Optional.of(photo))
        whenever(portfolioPhotoRepository.save(any<MasterPortfolioPhoto>())).thenAnswer { it.arguments[0] }

        mockMvc.perform(patch("/api/v1/admin/portfolio/${photo.id}/moderate")
            .contentType(MediaType.APPLICATION_JSON)
            .content("""{"status":"REJECTED","reason":"Contains inappropriate content"}""")
            .with(mockUser(role = Role.ADMIN, userId = actorId)))
            .andExpect(status().isOk)

        verify(portfolioPhotoRepository).save(argThat<MasterPortfolioPhoto> { moderationStatus == ModerationStatus.REJECTED })
    }

    @Test
    fun `PATCH moderate photo not found returns 404`() {
        val unknownId = UUID.fromString("00000000-0000-0000-0000-000000000099")
        whenever(portfolioPhotoRepository.findById(unknownId)).thenReturn(Optional.empty())

        mockMvc.perform(patch("/api/v1/admin/portfolio/$unknownId/moderate")
            .contentType(MediaType.APPLICATION_JSON)
            .content("""{"status":"REJECTED","reason":"Contains inappropriate content"}""")
            .with(mockUser(role = Role.ADMIN, userId = actorId)))
            .andExpect(status().isNotFound)
    }

    // --- Service Categories ---

    @Test
    fun `GET uncategorized returns 200 with report DTO`() {
        val report = UncategorizedReportDto(
            totalUncategorized = 5,
            page = 0,
            size = 50,
            totalPages = 1,
            services = listOf(
                UncategorizedServiceDto(
                    serviceId = UUID.fromString("00000000-0000-0000-0000-000000000020"),
                    serviceName = "Стрижка",
                    masterId = UUID.fromString("00000000-0000-0000-0000-000000000010"),
                    masterDisplayName = "Мастер Анна",
                    createdAt = Instant.parse("2025-06-01T10:00:00Z"),
                ),
            ),
        )
        whenever(serviceCategoryAdminService.listUncategorized(0, 50)).thenReturn(report)

        mockMvc.perform(get("/api/v1/admin/services/uncategorized").with(mockUser(role = Role.ADMIN, userId = actorId)))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.data.totalUncategorized").value(5))
            .andExpect(jsonPath("$.data.services[0].serviceName").value("Стрижка"))
    }

    @Test
    fun `PATCH service category returns 200 with result`() {
        val serviceId = UUID.fromString("00000000-0000-0000-0000-000000000020")
        val result = SetCategoryResultDto(
            service = MasterServiceDto(
                id = serviceId, title = "Стрижка", price = 2000,
                durationMinutes = 60, isActive = true, category = ServiceCategory.HAIR,
            ),
            oldCategory = null,
            newCategory = ServiceCategory.HAIR,
        )
        whenever(serviceCategoryAdminService.setCategory(eq(serviceId), eq(ServiceCategory.HAIR), any(), any()))
            .thenReturn(result)

        mockMvc.perform(
            patch("/api/v1/admin/services/$serviceId/category")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""{"category":"HAIR"}""")
                .with(mockUser(role = Role.ADMIN, userId = actorId))
        )
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.data.newCategory").value("HAIR"))
            .andExpect(jsonPath("$.data.oldCategory").doesNotExist())
    }

    @Test
    fun `PATCH service category with unknown ID returns 404`() {
        val unknownId = UUID.fromString("00000000-0000-0000-0000-000000000099")
        whenever(serviceCategoryAdminService.setCategory(eq(unknownId), any(), any(), any()))
            .thenThrow(com.qleex.common.exception.NotFoundException("Service not found"))

        mockMvc.perform(
            patch("/api/v1/admin/services/$unknownId/category")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""{"category":"HAIR"}""")
                .with(mockUser(role = Role.ADMIN, userId = actorId))
        )
            .andExpect(status().isNotFound)
    }

    @Test
    fun `PATCH bulk-category returns 200 with counts`() {
        val result = BulkCategoryResultDto(
            requestedCount = 3, matchedCount = 3, updatedCount = 2, category = ServiceCategory.NAILS,
        )
        whenever(serviceCategoryAdminService.bulkSetCategory(any(), eq(ServiceCategory.NAILS), eq(true), any(), any()))
            .thenReturn(result)

        mockMvc.perform(
            patch("/api/v1/admin/services/bulk-category")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""{"serviceIds":["${UUID.randomUUID()}","${UUID.randomUUID()}","${UUID.randomUUID()}"],"category":"NAILS","onlyIfNull":true}""")
                .with(mockUser(role = Role.ADMIN, userId = actorId))
        )
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.data.requestedCount").value(3))
            .andExpect(jsonPath("$.data.updatedCount").value(2))
            .andExpect(jsonPath("$.data.category").value("NAILS"))
    }

    @Test
    fun `PATCH bulk-category with empty list returns 400`() {
        mockMvc.perform(
            patch("/api/v1/admin/services/bulk-category")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""{"serviceIds":[],"category":"HAIR","onlyIfNull":true}""")
                .with(mockUser(role = Role.ADMIN, userId = actorId))
        )
            .andExpect(status().isBadRequest)
    }

    // --- Permission enforcement ---

    @Test
    fun `SUPPORT cannot access stats (no PERM_VIEW_PLATFORM_STATS)`() {
        mockMvc.perform(get("/api/v1/admin/stats").with(mockUser(role = Role.SUPPORT, userId = actorId)))
            .andExpect(status().isForbidden)
    }

    @Test
    fun `SUPPORT cannot change user role`() {
        mockMvc.perform(
            patch("/api/v1/admin/users/$userId/role")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""{"role":"MASTER","reason":"Should be denied"}""")
                .with(mockUser(role = Role.SUPPORT, userId = actorId))
        )
            .andExpect(status().isForbidden)
    }

    @Test
    fun `FINANCE cannot toggle featured`() {
        mockMvc.perform(
            patch("/api/v1/admin/masters/${UUID.randomUUID()}/featured")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""{"featured":true}""")
                .with(mockUser(role = Role.FINANCE, userId = actorId))
        )
            .andExpect(status().isForbidden)
    }

    @Test
    fun `FINANCE cannot view analytics`() {
        mockMvc.perform(get("/api/v1/admin/stats").with(mockUser(role = Role.FINANCE, userId = actorId)))
            .andExpect(status().isForbidden)
    }

    // --- Admin Booking Management ---

    private fun sampleBookingDto(): BookingDto = BookingDto.from(sampleBooking())

    private fun sampleActionResult(
        oldStatus: String = "PENDING",
        newStatus: String = "CANCELLED",
        action: String = "ADMIN_CANCEL",
        changed: Boolean = true,
        paymentOutcome: String? = "NoAction",
        promoOutcome: String? = null,
    ) = AdminBookingActionResult(
        booking = sampleBookingDto(),
        oldStatus = oldStatus,
        newStatus = newStatus,
        action = action,
        changed = changed,
        paymentOutcome = paymentOutcome,
        promoOutcome = promoOutcome,
    )

    @Test
    fun `POST cancel returns AdminBookingActionResult with correct fields`() {
        val result = sampleActionResult()
        whenever(bookingService.adminCancelBooking(any(), any(), any())).thenReturn(result)

        mockMvc.perform(
            post("/api/v1/admin/bookings/${UUID.randomUUID()}/cancel")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""{"reason":"Admin cancel for test reason"}""")
                .with(mockUser(role = Role.ADMIN, userId = actorId))
        )
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.data.oldStatus").value("PENDING"))
            .andExpect(jsonPath("$.data.newStatus").value("CANCELLED"))
            .andExpect(jsonPath("$.data.action").value("ADMIN_CANCEL"))
            .andExpect(jsonPath("$.data.changed").value(true))
            .andExpect(jsonPath("$.data.paymentOutcome").value("NoAction"))
    }

    @Test
    fun `POST cancel with short reason returns 400`() {
        mockMvc.perform(
            post("/api/v1/admin/bookings/${UUID.randomUUID()}/cancel")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""{"reason":"ab"}""")
                .with(mockUser(role = Role.ADMIN, userId = actorId))
        )
            .andExpect(status().isBadRequest)
    }

    @Test
    fun `POST cancel with blank reason returns 400`() {
        mockMvc.perform(
            post("/api/v1/admin/bookings/${UUID.randomUUID()}/cancel")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""{"reason":""}""")
                .with(mockUser(role = Role.ADMIN, userId = actorId))
        )
            .andExpect(status().isBadRequest)
    }

    @Test
    fun `POST cancel notFound returns 404`() {
        val bookingId = UUID.randomUUID()
        whenever(bookingService.adminCancelBooking(eq(bookingId), any(), any()))
            .thenThrow(NotFoundException("Booking not found"))

        mockMvc.perform(
            post("/api/v1/admin/bookings/$bookingId/cancel")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""{"reason":"Admin cancel not found test"}""")
                .with(mockUser(role = Role.ADMIN, userId = actorId))
        )
            .andExpect(status().isNotFound)
    }

    @Test
    fun `POST confirm success`() {
        val result = sampleActionResult(oldStatus = "PENDING", newStatus = "CONFIRMED", action = "ADMIN_CONFIRM")
        whenever(bookingService.adminConfirmBooking(any(), any(), any())).thenReturn(result)

        mockMvc.perform(
            post("/api/v1/admin/bookings/${UUID.randomUUID()}/confirm")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""{"reason":"Admin confirm for testing"}""")
                .with(mockUser(role = Role.ADMIN, userId = actorId))
        )
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.data.action").value("ADMIN_CONFIRM"))
            .andExpect(jsonPath("$.data.newStatus").value("CONFIRMED"))
    }

    @Test
    fun `POST confirm invalidStatus returns 409`() {
        val bookingId = UUID.randomUUID()
        whenever(bookingService.adminConfirmBooking(eq(bookingId), any(), any()))
            .thenThrow(BusinessRuleException(
                "Cannot confirm a booking with status CONFIRMED",
                ErrorCode.BOOKING_INVALID_STATUS_TRANSITION,
            ))

        mockMvc.perform(
            post("/api/v1/admin/bookings/$bookingId/confirm")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""{"reason":"Admin confirm again test"}""")
                .with(mockUser(role = Role.ADMIN, userId = actorId))
        )
            .andExpect(status().isConflict)
    }

    @Test
    fun `POST complete success`() {
        val result = sampleActionResult(oldStatus = "CONFIRMED", newStatus = "COMPLETED", action = "ADMIN_COMPLETE")
        whenever(bookingService.adminCompleteBooking(any(), any(), any())).thenReturn(result)

        mockMvc.perform(
            post("/api/v1/admin/bookings/${UUID.randomUUID()}/complete")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""{"reason":"Admin complete for testing"}""")
                .with(mockUser(role = Role.ADMIN, userId = actorId))
        )
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.data.action").value("ADMIN_COMPLETE"))
    }

    @Test
    fun `POST complete idempotent returns changed false`() {
        val result = sampleActionResult(
            oldStatus = "COMPLETED", newStatus = "COMPLETED", action = "ADMIN_COMPLETE",
            changed = false, paymentOutcome = null,
        )
        whenever(bookingService.adminCompleteBooking(any(), any(), any())).thenReturn(result)

        mockMvc.perform(
            post("/api/v1/admin/bookings/${UUID.randomUUID()}/complete")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""{"reason":"Admin complete again test"}""")
                .with(mockUser(role = Role.ADMIN, userId = actorId))
        )
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.data.changed").value(false))
    }

    @Test
    fun `POST no-show success`() {
        val result = sampleActionResult(
            oldStatus = "CONFIRMED", newStatus = "NO_SHOW", action = "ADMIN_NO_SHOW",
            paymentOutcome = "CaptureDeposit",
        )
        whenever(bookingService.adminMarkNoShow(any(), any(), any())).thenReturn(result)

        mockMvc.perform(
            post("/api/v1/admin/bookings/${UUID.randomUUID()}/no-show")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""{"reason":"Admin no-show for testing"}""")
                .with(mockUser(role = Role.ADMIN, userId = actorId))
        )
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.data.action").value("ADMIN_NO_SHOW"))
            .andExpect(jsonPath("$.data.paymentOutcome").value("CaptureDeposit"))
    }

    @Test
    fun `GET bookings by id returns enriched detail`() {
        val detail = AdminBookingDetailDto(
            booking = sampleBookingDto(),
            paymentStatus = "CAPTURED",
            paymentMode = "DEPOSIT_PLUS_CASH",
            promoCode = null,
            discountAmountKopecks = 0,
            rescheduleCount = 0,
            cancelledBy = null,
            isLateCancellation = false,
        )
        val bookingId = UUID.fromString("00000000-0000-0000-0000-000000000040")
        whenever(bookingService.getAdminBookingDetail(bookingId)).thenReturn(detail)

        mockMvc.perform(
            get("/api/v1/admin/bookings/$bookingId")
                .with(mockUser(role = Role.ADMIN, userId = actorId))
        )
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.data.paymentStatus").value("CAPTURED"))
            .andExpect(jsonPath("$.data.paymentMode").value("DEPOSIT_PLUS_CASH"))
    }

    @Test
    fun `GET bookings with filters works`() {
        whenever(bookingRepository.findAllFiltered(anyOrNull(), anyOrNull(), anyOrNull(), anyOrNull(), anyOrNull(), any()))
            .thenReturn(PageImpl(listOf(sampleBooking())))

        mockMvc.perform(
            get("/api/v1/admin/bookings")
                .param("status", "PENDING")
                .param("page", "0").param("size", "10")
                .with(mockUser(role = Role.ADMIN, userId = actorId))
        )
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.data[0].masterName").value("Master"))
    }

    @Test
    fun `SUPPORT cannot POST cancel (no PERM_MANAGE_BOOKINGS)`() {
        mockMvc.perform(
            post("/api/v1/admin/bookings/${UUID.randomUUID()}/cancel")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""{"reason":"Support should not cancel"}""")
                .with(mockUser(role = Role.SUPPORT, userId = actorId))
        )
            .andExpect(status().isForbidden)
    }
}
