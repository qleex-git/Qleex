package com.qleex.users

import com.qleex.TestSecurityArgumentResolver
import com.qleex.audit.AuditService
import com.qleex.common.exception.BusinessRuleException
import com.qleex.common.exception.NotFoundException
import com.qleex.mockUser
import com.qleex.security.JwtAuthFilter
import com.qleex.security.JwtService
import com.qleex.security.RateLimitFilter
import com.qleex.testUser
import com.qleex.users.entity.RefreshToken
import com.qleex.users.enums.Role
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.doThrow
import org.mockito.kotlin.eq
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest
import org.springframework.context.annotation.Import
import org.springframework.test.context.bean.override.mockito.MockitoBean
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import java.time.Instant
import java.util.UUID

@WebMvcTest(SessionsController::class)
@AutoConfigureMockMvc(addFilters = false)
@Import(TestSecurityArgumentResolver::class)
class SessionsControllerTest {

    @Autowired lateinit var mockMvc: MockMvc

    @MockitoBean lateinit var sessionsService: SessionsService

    @MockitoBean lateinit var jwtService: JwtService

    @MockitoBean lateinit var auditService: AuditService

    @MockitoBean lateinit var jwtAuthFilter: JwtAuthFilter

    @MockitoBean lateinit var rateLimitFilter: RateLimitFilter
    @MockitoBean lateinit var staffIpAllowlistFilter: com.qleex.security.StaffIpAllowlistFilter

    private val currentSid = UUID.fromString("11111111-1111-1111-1111-111111111111")
    private val otherSid = UUID.fromString("22222222-2222-2222-2222-222222222222")

    private fun mkRt(sessionId: UUID, rowId: UUID = UUID.randomUUID()): RefreshToken {
        val rt = RefreshToken(
            user = testUser(),
            tokenHash = "hash-${sessionId.leastSignificantBits}",
            deviceId = "device",
            expiresAt = Instant.parse("2026-06-25T10:00:00Z"),
            sessionId = sessionId,
            lastUsedAt = Instant.parse("2026-05-25T10:00:00Z"),
            userAgentShort = "Mozilla/5.0 Test",
            ipPrefix = "95.123.45.0/24",
            createdAt = Instant.now(),
        )
        val idField = RefreshToken::class.java.getDeclaredField("id")
        idField.isAccessible = true
        idField.set(rt, rowId)
        return rt
    }

    @Test
    fun `GET sessions returns list with current flag for caller's sid`() {
        whenever(sessionsService.listForUser(any())).thenReturn(listOf(mkRt(currentSid), mkRt(otherSid)))
        whenever(jwtService.extractSessionId(any())).thenReturn(currentSid)

        mockMvc.perform(
            get("/api/v1/app/me/sessions")
                .header("Authorization", "Bearer dummy-token")
                .with(mockUser(Role.CLIENT)),
        )
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.success").value(true))
            .andExpect(jsonPath("$.data[0].sessionId").value(currentSid.toString()))
            .andExpect(jsonPath("$.data[0].current").value(true))
            .andExpect(jsonPath("$.data[1].sessionId").value(otherSid.toString()))
            .andExpect(jsonPath("$.data[1].current").value(false))
    }

    @Test
    fun `GET sessions without sid in JWT marks all rows as not-current`() {
        whenever(sessionsService.listForUser(any())).thenReturn(listOf(mkRt(currentSid), mkRt(otherSid)))
        whenever(jwtService.extractSessionId(any())).thenReturn(null)

        mockMvc.perform(
            get("/api/v1/app/me/sessions")
                .header("Authorization", "Bearer pre-V68-token")
                .with(mockUser(Role.CLIENT)),
        )
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.data[0].current").value(false))
            .andExpect(jsonPath("$.data[1].current").value(false))
    }

    @Test
    fun `DELETE current session is rejected with directive error`() {
        whenever(jwtService.extractSessionId(any())).thenReturn(currentSid)
        doThrow(BusinessRuleException("Use /logout to end the current session"))
            .whenever(sessionsService).revokeOne(any(), any(), eq(currentSid))

        mockMvc.perform(
            delete("/api/v1/app/me/sessions/${UUID.randomUUID()}")
                .header("Authorization", "Bearer dummy-token")
                .with(mockUser(Role.CLIENT)),
        )
            .andExpect(status().isConflict)  // BusinessRuleException → 409
    }

    @Test
    fun `DELETE other session succeeds`() {
        whenever(jwtService.extractSessionId(any())).thenReturn(currentSid)
        val rowId = UUID.randomUUID()

        mockMvc.perform(
            delete("/api/v1/app/me/sessions/$rowId")
                .header("Authorization", "Bearer dummy-token")
                .with(mockUser(Role.CLIENT)),
        )
            .andExpect(status().isOk)

        verify(sessionsService).revokeOne(any(), eq(rowId), eq(currentSid))
    }

    @Test
    fun `DELETE foreign user's session 404s instead of leaking existence`() {
        whenever(jwtService.extractSessionId(any())).thenReturn(currentSid)
        doThrow(NotFoundException("Session not found"))
            .whenever(sessionsService).revokeOne(any(), any(), any())

        mockMvc.perform(
            delete("/api/v1/app/me/sessions/${UUID.randomUUID()}")
                .header("Authorization", "Bearer dummy-token")
                .with(mockUser(Role.CLIENT)),
        )
            .andExpect(status().isNotFound)
    }

    @Test
    fun `POST revoke-other deletes all but current`() {
        whenever(jwtService.extractSessionId(any())).thenReturn(currentSid)
        whenever(sessionsService.revokeOther(any(), eq(currentSid))).thenReturn(3)

        mockMvc.perform(
            post("/api/v1/app/me/sessions/revoke-other")
                .header("Authorization", "Bearer dummy-token")
                .with(mockUser(Role.CLIENT)),
        )
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.data.revokedCount").value(3))
    }

    @Test
    fun `POST revoke-other without sid in token returns 401`() {
        whenever(jwtService.extractSessionId(any())).thenReturn(null)

        mockMvc.perform(
            post("/api/v1/app/me/sessions/revoke-other")
                .header("Authorization", "Bearer pre-V68-token")
                .with(mockUser(Role.CLIENT)),
        )
            .andExpect(status().isUnauthorized)

        verify(sessionsService, never()).revokeOther(any(), any())
    }
}
