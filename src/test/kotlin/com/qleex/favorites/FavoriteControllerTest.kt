package com.qleex.favorites

import com.qleex.TestSecurityArgumentResolver
import com.qleex.common.exception.BusinessRuleException
import com.qleex.common.exception.NotFoundException
import com.qleex.masters.dto.MasterProfileSummaryDto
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
import org.springframework.test.context.bean.override.mockito.MockitoBean
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.*
import java.util.UUID

@WebMvcTest(FavoriteController::class)
@AutoConfigureMockMvc(addFilters = false)
@Import(TestSecurityArgumentResolver::class)
class FavoriteControllerTest {

    @Autowired lateinit var mockMvc: MockMvc

    @MockitoBean lateinit var favoriteService: FavoriteService

    @MockitoBean lateinit var jwtService: JwtService

    @MockitoBean lateinit var jwtAuthFilter: JwtAuthFilter

    @MockitoBean lateinit var rateLimitFilter: RateLimitFilter
    @MockitoBean lateinit var staffIpAllowlistFilter: com.qleex.security.StaffIpAllowlistFilter

    private val masterId = UUID.fromString("00000000-0000-0000-0000-000000000010")

    @Test
    fun `POST favorite returns 200`() {
        mockMvc.perform(
            post("/api/v1/app/favorites/$masterId")
                .with(mockUser(Role.CLIENT))
        )
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.success").value(true))

        verify(favoriteService).addFavorite(any(), eq(masterId))
    }

    @Test
    fun `POST favorite returns 404 when master not found`() {
        whenever(favoriteService.addFavorite(any(), eq(masterId)))
            .thenThrow(NotFoundException("Master not found"))

        mockMvc.perform(
            post("/api/v1/app/favorites/$masterId")
                .with(mockUser(Role.CLIENT))
        )
            .andExpect(status().isNotFound)
    }

    @Test
    fun `POST favorite returns 409 when max reached`() {
        whenever(favoriteService.addFavorite(any(), eq(masterId)))
            .thenThrow(BusinessRuleException("Maximum 100 favorites reached"))

        mockMvc.perform(
            post("/api/v1/app/favorites/$masterId")
                .with(mockUser(Role.CLIENT))
        )
            .andExpect(status().isConflict)
    }

    @Test
    fun `DELETE favorite returns 200`() {
        mockMvc.perform(
            delete("/api/v1/app/favorites/$masterId")
                .with(mockUser(Role.CLIENT))
        )
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.success").value(true))

        verify(favoriteService).removeFavorite(any(), eq(masterId))
    }

    @Test
    fun `GET favorites returns list`() {
        val dto = MasterProfileSummaryDto(
            id = masterId,
            displayName = "Master",
            avatarUrl = null,
            bio = null,
            city = "Moscow",
            services = emptyList(),
            averageRating = null,
            reviewCount = 0,
            isFeatured = false,
            slug = null,
            salonId = null,
            salonName = null,
            badges = emptyList(),
        )
        whenever(favoriteService.getFavoriteMasters(any())).thenReturn(listOf(dto))

        mockMvc.perform(
            get("/api/v1/app/favorites")
                .with(mockUser(Role.CLIENT))
        )
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.success").value(true))
            .andExpect(jsonPath("$.data[0].displayName").value("Master"))
    }

    @Test
    fun `GET favorite ids returns set`() {
        whenever(favoriteService.getFavoriteIds(any())).thenReturn(setOf(masterId))

        mockMvc.perform(
            get("/api/v1/app/favorites/ids")
                .with(mockUser(Role.CLIENT))
        )
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.success").value(true))
            .andExpect(jsonPath("$.data[0]").value(masterId.toString()))
    }
}
