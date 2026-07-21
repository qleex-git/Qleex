package com.qleex.favorites

import com.qleex.TestSecurityArgumentResolver
import com.qleex.favorites.dto.BULK_FAVORITES_MAX_IDS
import com.qleex.favorites.dto.BulkFavoriteRejection
import com.qleex.favorites.dto.BulkFavoriteRejectionReason
import com.qleex.favorites.dto.BulkFavoritesResultDto
import com.qleex.mockUser
import com.qleex.security.JwtAuthFilter
import com.qleex.security.JwtService
import com.qleex.security.RateLimitFilter
import com.qleex.users.enums.Role
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.eq
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest
import org.springframework.context.annotation.Import
import org.springframework.http.MediaType
import org.springframework.test.context.bean.override.mockito.MockitoBean
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import java.util.UUID

@WebMvcTest(FavoriteController::class)
@AutoConfigureMockMvc(addFilters = false)
@Import(TestSecurityArgumentResolver::class)
class FavoriteBulkControllerTest {

    @Autowired lateinit var mockMvc: MockMvc

    @MockitoBean lateinit var favoriteService: FavoriteService

    @MockitoBean lateinit var jwtService: JwtService

    @MockitoBean lateinit var jwtAuthFilter: JwtAuthFilter

    @MockitoBean lateinit var rateLimitFilter: RateLimitFilter

    @MockitoBean lateinit var staffIpAllowlistFilter: com.qleex.security.StaffIpAllowlistFilter

    private fun id(n: Int): UUID = UUID.fromString("00000000-0000-0000-0000-%012d".format(n))

    private fun body(ids: List<UUID>): String =
        """{"masterIds":[${ids.joinToString(",") { "\"$it\"" }}]}"""

    @Test
    fun `POST bulk returns 200 with per-id verdicts`() {
        val added = id(10)
        val skipped = id(11)
        val rejected = id(12)
        whenever(favoriteService.addFavoritesBulk(any(), any())).thenReturn(
            BulkFavoritesResultDto(
                added = listOf(added),
                skipped = listOf(skipped),
                rejected = listOf(BulkFavoriteRejection(rejected, BulkFavoriteRejectionReason.NOT_FOUND)),
            ),
        )

        mockMvc.perform(
            post("/api/v1/app/favorites/bulk")
                .contentType(MediaType.APPLICATION_JSON)
                .content(body(listOf(added, skipped, rejected)))
                .with(mockUser(Role.CLIENT)),
        )
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.success").value(true))
            .andExpect(jsonPath("$.data.added[0]").value(added.toString()))
            .andExpect(jsonPath("$.data.skipped[0]").value(skipped.toString()))
            .andExpect(jsonPath("$.data.rejected[0].masterId").value(rejected.toString()))
            .andExpect(jsonPath("$.data.rejected[0].reason").value("NOT_FOUND"))

        verify(favoriteService).addFavoritesBulk(any(), eq(listOf(added, skipped, rejected)))
    }

    @Test
    fun `an oversize payload is refused with 400 and never reaches the service`() {
        val ids = (1..BULK_FAVORITES_MAX_IDS + 1).map { id(it) }

        mockMvc.perform(
            post("/api/v1/app/favorites/bulk")
                .contentType(MediaType.APPLICATION_JSON)
                .content(body(ids))
                .with(mockUser(Role.CLIENT)),
        )
            .andExpect(status().isBadRequest)

        verify(favoriteService, never()).addFavoritesBulk(any(), any())
    }

    @Test
    fun `a payload exactly at the cap is accepted`() {
        val ids = (1..BULK_FAVORITES_MAX_IDS).map { id(it) }
        whenever(favoriteService.addFavoritesBulk(any(), any()))
            .thenReturn(BulkFavoritesResultDto(ids, emptyList(), emptyList()))

        mockMvc.perform(
            post("/api/v1/app/favorites/bulk")
                .contentType(MediaType.APPLICATION_JSON)
                .content(body(ids))
                .with(mockUser(Role.CLIENT)),
        )
            .andExpect(status().isOk)
    }

    /**
     * The whole `/api/v1/app` zone is `.authenticated()` with no role guard — the same zone
     * the single-add path lives in, where a MASTER can favourite another master.
     * The bulk endpoint deliberately does NOT add a `@PreAuthorize("hasRole('CLIENT')")`
     * that the endpoint it replaces does not have.
     */
    @Test
    fun `a MASTER caller is accepted — bulk matches the single-add authorization zone`() {
        whenever(favoriteService.addFavoritesBulk(any(), any()))
            .thenReturn(BulkFavoritesResultDto(emptyList(), emptyList(), emptyList()))

        mockMvc.perform(
            post("/api/v1/app/favorites/bulk")
                .contentType(MediaType.APPLICATION_JSON)
                .content(body(listOf(id(10))))
                .with(mockUser(Role.MASTER)),
        )
            .andExpect(status().isOk)
    }

    @Test
    fun `a malformed id is a 400, not a 500`() {
        mockMvc.perform(
            post("/api/v1/app/favorites/bulk")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""{"masterIds":["not-a-uuid"]}""")
                .with(mockUser(Role.CLIENT)),
        )
            .andExpect(status().isBadRequest)

        verify(favoriteService, never()).addFavoritesBulk(any(), any())
    }
}
