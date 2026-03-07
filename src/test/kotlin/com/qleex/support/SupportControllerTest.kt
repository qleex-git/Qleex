package com.qleex.support

import com.qleex.admin.dto.AdminUserDtoAssembler
import com.qleex.bookings.entity.Booking
import com.qleex.bookings.repository.BookingRepository
import com.qleex.masters.entity.MasterProfile
import com.qleex.masters.entity.MasterService
import com.qleex.security.JwtAuthFilter
import com.qleex.security.JwtService
import com.qleex.security.RateLimitFilter
import com.qleex.testUser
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
import org.springframework.test.context.bean.override.mockito.MockitoBean
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.*
import java.time.Instant
import java.util.*

@WebMvcTest(SupportController::class)
@AutoConfigureMockMvc(addFilters = false)
class SupportControllerTest {

    @Autowired lateinit var mockMvc: MockMvc

    @MockitoBean lateinit var bookingRepository: BookingRepository
    @MockitoBean lateinit var userRepository: UserRepository
    @MockitoBean lateinit var identityRepository: UserAuthIdentityRepository
    @MockitoBean lateinit var assembler: AdminUserDtoAssembler
    @MockitoBean lateinit var jwtService: JwtService
    @MockitoBean lateinit var jwtAuthFilter: JwtAuthFilter
    @MockitoBean lateinit var rateLimitFilter: RateLimitFilter

    private val userId = UUID.fromString("00000000-0000-0000-0000-000000000001")

    private fun setId(entity: Any, id: UUID) {
        val field = entity::class.java.getDeclaredField("id")
        field.isAccessible = true
        field.set(entity, id)
    }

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

    @Test
    fun `GET bookings returns paginated list`() {
        whenever(bookingRepository.findAll(any<Pageable>()))
            .thenReturn(PageImpl(listOf(sampleBooking())))

        mockMvc.perform(get("/api/v1/support/bookings"))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.data[0].masterName").value("Master"))
    }

    @Test
    fun `GET users without query returns paginated users`() {
        val user = testUser(id = userId)
        whenever(userRepository.findAll(any<Pageable>())).thenReturn(PageImpl(listOf(user)))
        whenever(assembler.assemble(listOf(user))).thenReturn(listOf(
            com.qleex.admin.dto.AdminUserDto.from(user, emptyList()),
        ))

        mockMvc.perform(get("/api/v1/support/users").param("page", "1").param("size", "10"))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.data[0].id").value(userId.toString()))
    }

    @Test
    fun `GET users with query searches by identifier`() {
        val user = testUser(id = userId)
        val identity = UserAuthIdentity(
            user = user, provider = AuthProvider.PHONE,
            providerUserId = "+79991234567", verified = true,
        )
        whenever(identityRepository.findTop200ByProviderUserIdContainingIgnoreCaseOrderByCreatedAtDesc("7999"))
            .thenReturn(listOf(identity))
        whenever(assembler.assemble(listOf(user))).thenReturn(listOf(
            com.qleex.admin.dto.AdminUserDto.from(user, listOf(identity)),
        ))

        mockMvc.perform(get("/api/v1/support/users").param("q", "7999"))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.data[0].identifiers[0].value").value("+79991234567"))
    }

    @Test
    fun `GET users with negative page returns 400`() {
        mockMvc.perform(get("/api/v1/support/users").param("page", "-1"))
            .andExpect(status().isBadRequest)
            .andExpect(jsonPath("$.error").value("page must be >= 0, size must be >= 1"))
    }

    @Test
    fun `GET users with zero size returns 400`() {
        mockMvc.perform(get("/api/v1/support/users").param("size", "0"))
            .andExpect(status().isBadRequest)
    }

    @Test
    fun `GET users with large size is capped to 100`() {
        whenever(userRepository.findAll(any<Pageable>())).thenReturn(PageImpl(emptyList()))
        whenever(assembler.assemble(emptyList())).thenReturn(emptyList())

        mockMvc.perform(get("/api/v1/support/users").param("size", "999"))
            .andExpect(status().isOk)

        verify(userRepository).findAll(argThat<Pageable> { pageSize == 100 })
    }

    @Test
    fun `GET tickets returns empty list`() {
        mockMvc.perform(get("/api/v1/support/tickets"))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.data").isArray)
            .andExpect(jsonPath("$.data").isEmpty)
    }
}
