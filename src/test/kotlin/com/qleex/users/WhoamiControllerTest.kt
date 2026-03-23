package com.qleex.users

import com.qleex.TestSecurityArgumentResolver
import com.qleex.mockUser
import com.qleex.security.JwtAuthFilter
import com.qleex.security.JwtService
import com.qleex.security.RateLimitFilter
import com.qleex.testUser
import org.springframework.context.annotation.Import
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
import org.springframework.http.MediaType
import org.springframework.test.context.bean.override.mockito.MockitoBean
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.*
import com.qleex.analytics.dto.ClientSelfStatsDto
import com.qleex.analytics.query.ClientSelfStatsQueries
import com.qleex.users.AccountDeletionService
import com.qleex.users.enums.UserStatus

@WebMvcTest(WhoamiController::class)
@AutoConfigureMockMvc(addFilters = false)
@Import(TestSecurityArgumentResolver::class)
class WhoamiControllerTest {

    @Autowired lateinit var mockMvc: MockMvc

    @MockitoBean lateinit var userAuthIdentityRepository: UserAuthIdentityRepository
    @MockitoBean lateinit var userRepository: UserRepository
    @MockitoBean lateinit var accountDeletionService: AccountDeletionService
    @MockitoBean lateinit var clientSelfStatsQueries: ClientSelfStatsQueries
    @MockitoBean lateinit var jwtService: JwtService
    @MockitoBean lateinit var jwtAuthFilter: JwtAuthFilter
    @MockitoBean lateinit var rateLimitFilter: RateLimitFilter

    @Test
    fun `GET me returns current user with phone and email`() {
        whenever(userAuthIdentityRepository.findAllByUserId(any())).thenReturn(listOf(
            UserAuthIdentity(
                user = testUser(),
                provider = AuthProvider.PHONE,
                providerUserId = "+79991234567",
                verified = true,
            ),
            UserAuthIdentity(
                user = testUser(),
                provider = AuthProvider.EMAIL,
                providerUserId = "test@example.com",
                verified = true,
            ),
        ))

        mockMvc.perform(get("/api/v1/app/me").with(mockUser(Role.CLIENT)))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.success").value(true))
            .andExpect(jsonPath("$.data.id").exists())
            .andExpect(jsonPath("$.data.role").value("CLIENT"))
            .andExpect(jsonPath("$.data.status").value("ACTIVE"))
            .andExpect(jsonPath("$.data.phone").value("+79991234567"))
            .andExpect(jsonPath("$.data.email").value("test@example.com"))
    }

    @Test
    fun `GET me returns user without phone when no PHONE identity`() {
        whenever(userAuthIdentityRepository.findAllByUserId(any())).thenReturn(emptyList())

        mockMvc.perform(get("/api/v1/app/me").with(mockUser(Role.MASTER)))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.data.role").value("MASTER"))
            .andExpect(jsonPath("$.data.phone").doesNotExist())
            .andExpect(jsonPath("$.data.email").doesNotExist())
    }

    @Test
    fun `PUT me updates user name`() {
        val savedUser = testUser(name = "Алиса")
        whenever(userRepository.save(any<User>())).thenReturn(savedUser)
        whenever(userAuthIdentityRepository.findAllByUserId(any())).thenReturn(emptyList())

        mockMvc.perform(
            put("/api/v1/app/me")
                .with(mockUser(Role.CLIENT))
                .contentType(MediaType.APPLICATION_JSON)
                .content("""{"name":"Алиса"}""")
        )
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.success").value(true))
            .andExpect(jsonPath("$.data.name").value("Алиса"))
    }

    @Test
    fun `PUT me returns 400 for blank name`() {
        mockMvc.perform(
            put("/api/v1/app/me")
                .with(mockUser(Role.CLIENT))
                .contentType(MediaType.APPLICATION_JSON)
                .content("""{"name":""}""")
        )
            .andExpect(status().isBadRequest)
    }

    @Test
    fun `DELETE me calls requestDeletion and returns updated user`() {
        whenever(userAuthIdentityRepository.findAllByUserId(any())).thenReturn(emptyList())
        doNothing().whenever(accountDeletionService).requestDeletion(any())

        mockMvc.perform(delete("/api/v1/app/me").with(mockUser(Role.CLIENT)))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.success").value(true))
            .andExpect(jsonPath("$.data.id").exists())
    }

    @Test
    fun `POST me restore calls restoreAccount and returns updated user`() {
        whenever(userAuthIdentityRepository.findAllByUserId(any())).thenReturn(emptyList())
        doNothing().whenever(accountDeletionService).restoreAccount(any())

        mockMvc.perform(post("/api/v1/app/me/restore").with(mockUser(Role.CLIENT)))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.success").value(true))
            .andExpect(jsonPath("$.data.id").exists())
    }

    @Test
    fun `GET me stats returns client self stats`() {
        val stats = ClientSelfStatsDto(
            totalBookings = 12,
            completedBookings = 10,
            totalSpentKopecks = 500000,
            uniqueMasters = 3,
            reviewsWritten = 5,
            favoriteCount = 2,
            memberSinceDays = 90,
            topServiceName = "Маникюр",
        )
        whenever(clientSelfStatsQueries.getMyStats(any())).thenReturn(stats)

        mockMvc.perform(get("/api/v1/app/me/stats").with(mockUser(Role.CLIENT)))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.success").value(true))
            .andExpect(jsonPath("$.data.totalBookings").value(12))
            .andExpect(jsonPath("$.data.completedBookings").value(10))
            .andExpect(jsonPath("$.data.totalSpentKopecks").value(500000))
            .andExpect(jsonPath("$.data.uniqueMasters").value(3))
            .andExpect(jsonPath("$.data.topServiceName").value("Маникюр"))
    }
}
