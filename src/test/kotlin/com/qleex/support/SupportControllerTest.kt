package com.qleex.support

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
import org.springframework.data.domain.Sort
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
    fun `GET users without query returns all users`() {
        val user = testUser(id = userId)
        whenever(userRepository.findAll(any<Sort>())).thenReturn(listOf(user))
        whenever(identityRepository.findAllByUserId(userId)).thenReturn(emptyList())

        mockMvc.perform(get("/api/v1/support/users"))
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
        whenever(identityRepository.findAllByProviderUserIdContainingIgnoreCase("7999"))
            .thenReturn(listOf(identity))
        whenever(identityRepository.findAllByUserId(userId)).thenReturn(listOf(identity))

        mockMvc.perform(get("/api/v1/support/users").param("q", "7999"))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.data[0].identifiers[0].value").value("+79991234567"))
    }

    @Test
    fun `GET tickets returns empty list`() {
        mockMvc.perform(get("/api/v1/support/tickets"))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.data").isArray)
            .andExpect(jsonPath("$.data").isEmpty)
    }
}
