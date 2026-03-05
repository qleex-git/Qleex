package com.qleex.admin

import com.qleex.audit.AuditEvent
import com.qleex.audit.AuditRepository
import com.qleex.bookings.entity.Booking
import com.qleex.bookings.enums.BookingStatus
import com.qleex.bookings.repository.BookingRepository
import com.qleex.masters.entity.MasterProfile
import com.qleex.masters.entity.MasterService
import com.qleex.masters.repository.MasterPortfolioPhotoRepository
import com.qleex.masters.repository.MasterProfileRepository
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
class AdminControllerTest {

    @Autowired lateinit var mockMvc: MockMvc

    @MockitoBean lateinit var userRepository: UserRepository
    @MockitoBean lateinit var identityRepository: UserAuthIdentityRepository
    @MockitoBean lateinit var masterRepository: MasterProfileRepository
    @MockitoBean lateinit var bookingRepository: BookingRepository
    @MockitoBean lateinit var auditRepository: AuditRepository
    @MockitoBean lateinit var portfolioPhotoRepository: MasterPortfolioPhotoRepository
    @MockitoBean lateinit var jwtService: JwtService
    @MockitoBean lateinit var jwtAuthFilter: JwtAuthFilter
    @MockitoBean lateinit var rateLimitFilter: RateLimitFilter

    private val userId = UUID.fromString("00000000-0000-0000-0000-000000000001")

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

        mockMvc.perform(get("/api/v1/admin/stats"))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.data.totalUsers").value(100))
            .andExpect(jsonPath("$.data.totalMasters").value(15))
            .andExpect(jsonPath("$.data.totalBookings").value(50))
            .andExpect(jsonPath("$.data.pendingBookings").value(1))
    }

    // --- Users ---

    @Test
    fun `GET users returns list`() {
        val user = sampleUser()
        whenever(userRepository.findAll(any<Pageable>())).thenReturn(PageImpl(listOf(user)))
        whenever(identityRepository.findAllByUserId(userId)).thenReturn(listOf(sampleIdentity(user)))

        mockMvc.perform(get("/api/v1/admin/users"))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.data[0].id").value(userId.toString()))
            .andExpect(jsonPath("$.data[0].role").value("CLIENT"))
            .andExpect(jsonPath("$.data[0].identifiers[0].value").value("+79991234567"))
    }

    @Test
    fun `GET user by id returns user`() {
        val user = sampleUser()
        whenever(userRepository.findById(userId)).thenReturn(Optional.of(user))
        whenever(identityRepository.findAllByUserId(userId)).thenReturn(listOf(sampleIdentity(user)))

        mockMvc.perform(get("/api/v1/admin/users/$userId"))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.data.id").value(userId.toString()))
    }

    @Test
    fun `GET user by id returns 404 when not found`() {
        whenever(userRepository.findById(userId)).thenReturn(Optional.empty())

        mockMvc.perform(get("/api/v1/admin/users/$userId"))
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
                .content("""{"role":"MASTER"}""")
        )
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.data.role").value("MASTER"))

        verify(userRepository).updateRole(userId, Role.MASTER)
    }

    @Test
    fun `PATCH change status returns updated user`() {
        val user = sampleUser()
        whenever(userRepository.findById(userId)).thenReturn(Optional.of(user), Optional.of(user))
        whenever(identityRepository.findAllByUserId(userId)).thenReturn(emptyList())

        mockMvc.perform(
            patch("/api/v1/admin/users/$userId/status")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""{"status":"SUSPENDED"}""")
        )
            .andExpect(status().isOk)

        verify(userRepository).updateStatus(eq(userId), any())
    }

    // --- Bookings ---

    @Test
    fun `GET bookings returns paginated list`() {
        whenever(bookingRepository.findAll(any<Pageable>()))
            .thenReturn(PageImpl(listOf(sampleBooking())))

        mockMvc.perform(get("/api/v1/admin/bookings").param("page", "0").param("size", "10"))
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
        )
            .andExpect(status().isNotFound)
    }

    // --- Audit ---

    @Test
    fun `GET audit returns paginated list`() {
        whenever(auditRepository.findAll(any<Pageable>()))
            .thenReturn(PageImpl(listOf(sampleAuditEvent())))

        mockMvc.perform(get("/api/v1/admin/audit").param("page", "0").param("size", "50"))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.data[0].action").value("LOGIN"))
    }
}
