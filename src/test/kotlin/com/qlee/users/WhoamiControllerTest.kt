package com.qlee.users

import com.qlee.TestSecurityArgumentResolver
import com.qlee.mockUser
import com.qlee.security.JwtAuthFilter
import com.qlee.security.JwtService
import com.qlee.testUser
import org.springframework.context.annotation.Import
import com.qlee.users.entity.UserAuthIdentity
import com.qlee.users.enums.AuthProvider
import com.qlee.users.enums.Role
import com.qlee.users.repository.UserAuthIdentityRepository
import org.junit.jupiter.api.Test
import org.mockito.kotlin.*
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest
import org.springframework.test.context.bean.override.mockito.MockitoBean
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.*

@WebMvcTest(WhoamiController::class)
@AutoConfigureMockMvc(addFilters = false)
@Import(TestSecurityArgumentResolver::class)
class WhoamiControllerTest {

    @Autowired lateinit var mockMvc: MockMvc

    @MockitoBean lateinit var userAuthIdentityRepository: UserAuthIdentityRepository
    @MockitoBean lateinit var jwtService: JwtService
    @MockitoBean lateinit var jwtAuthFilter: JwtAuthFilter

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
}
