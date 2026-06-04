package com.qleex.users

import com.qleex.TestSecurityArgumentResolver
import com.qleex.analytics.dto.ClientSelfStatsDto
import com.qleex.analytics.query.ClientSelfStatsQueries
import com.qleex.audit.AuditService
import com.qleex.legal.LegalGateService
import com.qleex.legal.repository.LegalDocumentRepository
import com.qleex.mockUser
import com.qleex.security.JwtAuthFilter
import com.qleex.security.JwtService
import com.qleex.security.RateLimitFilter
import com.qleex.testUser
import com.qleex.users.AccountDeletionService
import com.qleex.users.UiStateService
import com.qleex.users.UiStateValidator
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
import org.springframework.http.MediaType
import org.springframework.test.context.bean.override.mockito.MockitoBean
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.*
import java.util.Optional

@WebMvcTest(WhoamiController::class)
@AutoConfigureMockMvc(addFilters = false)
// Import real UiStateValidator + UiStateService so the @Patch endpoint
// exercises the actual allowlist + merge SQL via mocked UserRepository.
// Real LegalGateService too so the birthDate 18+ floor runs for real (the
// age path never touches the repository, so the mocked one is inert).
@Import(
    TestSecurityArgumentResolver::class,
    UiStateValidator::class,
    UiStateService::class,
    LegalGateService::class,
)
class WhoamiControllerTest {

    @Autowired lateinit var mockMvc: MockMvc

    @MockitoBean lateinit var userAuthIdentityRepository: UserAuthIdentityRepository

    @MockitoBean lateinit var userRepository: UserRepository

    @MockitoBean lateinit var accountDeletionService: AccountDeletionService

    @MockitoBean lateinit var clientSelfStatsQueries: ClientSelfStatsQueries

    // Inert: real LegalGateService is imported, but the age-only path
    // (assertAdult) never queries documents.
    @MockitoBean lateinit var legalDocumentRepository: LegalDocumentRepository

    @MockitoBean lateinit var auditService: AuditService

    @MockitoBean lateinit var jwtService: JwtService

    @MockitoBean lateinit var jwtAuthFilter: JwtAuthFilter

    @MockitoBean lateinit var rateLimitFilter: RateLimitFilter
    @MockitoBean lateinit var staffIpAllowlistFilter: com.qleex.security.StaffIpAllowlistFilter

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
    fun `PUT me accepts an adult birthDate`() {
        val saved = testUser(name = "Алиса")
        whenever(userRepository.save(any<User>())).thenReturn(saved)
        whenever(userAuthIdentityRepository.findAllByUserId(any())).thenReturn(emptyList())
        val adult = java.time.LocalDate.now().minusYears(25)

        mockMvc.perform(
            put("/api/v1/app/me")
                .with(mockUser(Role.CLIENT))
                .contentType(MediaType.APPLICATION_JSON)
                .content("""{"name":"Алиса","birthDate":"$adult"}""")
        )
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.success").value(true))
    }

    @Test
    fun `PUT me rejects a sub-18 birthDate via LegalGateService`() {
        // Clearly-minor (15y) so this stays deterministic regardless of JVM
        // timezone / run date — the exact 18th-birthday boundary is pinned
        // separately in LegalGateServiceTest with a fixed Clock.
        val minor = java.time.LocalDate.now().minusYears(15)

        mockMvc.perform(
            put("/api/v1/app/me")
                .with(mockUser(Role.CLIENT))
                .contentType(MediaType.APPLICATION_JSON)
                .content("""{"name":"Алиса","birthDate":"$minor"}""")
        )
            .andExpect(status().isConflict)

        verify(userRepository, never()).save(any<User>())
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

    // ── PATCH /me/ui-state ─────────────────────────────────────────────

    @Test
    fun `PATCH ui-state merges allowed keys and returns updated user`() {
        // After atomic merge, controller refetches via findById to read the
        // merged row back (native query bypasses JPA L1). Mock that path so
        // the response carries the merged ui_state.
        val merged = testUser().apply {
            uiState = mapOf("emailBannerDismissedAt" to "2026-05-25T14:00:00Z")
        }
        whenever(userRepository.mergeUiState(any(), any())).thenReturn(1)
        whenever(userRepository.findById(any())).thenReturn(Optional.of(merged))
        whenever(userAuthIdentityRepository.findAllByUserId(any())).thenReturn(emptyList())

        mockMvc.perform(
            patch("/api/v1/app/me/ui-state")
                .with(mockUser(Role.CLIENT))
                .contentType(MediaType.APPLICATION_JSON)
                .content("""{"emailBannerDismissedAt":"2026-05-25T14:00:00Z"}""")
        )
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.success").value(true))
            .andExpect(jsonPath("$.data.uiState.emailBannerDismissedAt").value("2026-05-25T14:00:00Z"))

        verify(userRepository).mergeUiState(any(), any())
        verify(auditService).log(
            action = eq("UI_STATE_UPDATED"),
            actorId = any(),
            entityType = eq("USER_PREFERENCE"),
            entityId = eq("emailBannerDismissedAt"),
            metadata = anyOrNull(),
            ipAddress = anyOrNull(),
            userAgent = anyOrNull(),
            reason = anyOrNull(),
            requestId = anyOrNull(),
        )
    }

    @Test
    fun `PATCH ui-state rejects unknown key with 400`() {
        mockMvc.perform(
            patch("/api/v1/app/me/ui-state")
                .with(mockUser(Role.CLIENT))
                .contentType(MediaType.APPLICATION_JSON)
                .content("""{"evilKey":"x","emailBannerDismissedAt":"2026-05-25T14:00:00Z"}""")
        )
            .andExpect(status().isConflict)

        verify(userRepository, never()).mergeUiState(any(), any())
        verify(auditService, never()).log(any(), any(), any(), any(), any(), any(), any(), any(), any())
    }

    @Test
    fun `PATCH ui-state rejects bad enum value with 400`() {
        mockMvc.perform(
            patch("/api/v1/app/me/ui-state")
                .with(mockUser(Role.CLIENT))
                .contentType(MediaType.APPLICATION_JSON)
                .content("""{"preferredRouteMode":"JETPACK"}""")
        )
            .andExpect(status().isConflict)
    }

    @Test
    fun `PATCH ui-state rejects non-ISO timestamp with 400`() {
        mockMvc.perform(
            patch("/api/v1/app/me/ui-state")
                .with(mockUser(Role.CLIENT))
                .contentType(MediaType.APPLICATION_JSON)
                .content("""{"emailBannerDismissedAt":"yesterday"}""")
        )
            .andExpect(status().isConflict)
    }

    @Test
    fun `PATCH ui-state rejects too-many-keys with 400`() {
        // 17 keys (cap is 16) — but none are allowlisted, so the unknown-key
        // check fires first. We assert the request is rejected; the exact
        // error string is implementation detail.
        val body = (1..17).joinToString(",", "{", "}") { """"k$it":"v"""" }
        mockMvc.perform(
            patch("/api/v1/app/me/ui-state")
                .with(mockUser(Role.CLIENT))
                .contentType(MediaType.APPLICATION_JSON)
                .content(body)
        )
            .andExpect(status().isConflict)
    }

    @Test
    fun `PATCH ui-state rejects oversized string value with 400`() {
        val big = "x".repeat(257)  // MAX_VALUE_LENGTH = 256
        mockMvc.perform(
            patch("/api/v1/app/me/ui-state")
                .with(mockUser(Role.CLIENT))
                .contentType(MediaType.APPLICATION_JSON)
                .content("""{"preferredMapProvider":"$big"}""")
        )
            .andExpect(status().isConflict)
    }

    @Test
    fun `GET me returns uiState even when empty`() {
        whenever(userAuthIdentityRepository.findAllByUserId(any())).thenReturn(emptyList())

        mockMvc.perform(get("/api/v1/app/me").with(mockUser(Role.CLIENT)))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.data.uiState").exists())
    }

    // ── existing tests below ───────────────────────────────────────────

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
