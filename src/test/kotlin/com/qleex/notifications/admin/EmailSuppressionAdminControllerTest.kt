package com.qleex.notifications.admin

import com.qleex.TestSecurityArgumentResolver
import com.qleex.audit.AuditService
import com.qleex.mockUser
import com.qleex.notifications.EmailSuppressionService
import com.qleex.notifications.entity.EmailSuppression
import com.qleex.security.JwtAuthFilter
import com.qleex.security.JwtService
import com.qleex.security.RateLimitFilter
import com.qleex.users.enums.Role
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.argThat
import org.mockito.kotlin.eq
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest
import org.springframework.context.annotation.Import
import org.springframework.data.domain.PageRequest
import org.springframework.test.context.bean.override.mockito.MockitoBean
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import java.time.Instant
import java.util.UUID

@WebMvcTest(EmailSuppressionAdminController::class)
@AutoConfigureMockMvc(addFilters = false)
@Import(TestSecurityArgumentResolver::class)
class EmailSuppressionAdminControllerTest {

    @Autowired lateinit var mockMvc: MockMvc

    @MockitoBean lateinit var suppressionService: EmailSuppressionService

    @MockitoBean lateinit var auditService: AuditService

    @MockitoBean lateinit var jwtService: JwtService

    @MockitoBean lateinit var jwtAuthFilter: JwtAuthFilter

    @MockitoBean lateinit var rateLimitFilter: RateLimitFilter
    @MockitoBean lateinit var staffIpAllowlistFilter: com.qleex.security.StaffIpAllowlistFilter

    // tools.jackson.databind.ObjectMapper auto-wired by Spring Boot 4 — no need to mock.

    private val adminId = UUID.fromString("00000000-0000-0000-0000-0000000000a0")

    private fun sample(
        email: String = "bounced@example.com",
        reason: EmailSuppression.Reason = EmailSuppression.Reason.HARD_BOUNCE,
    ) = EmailSuppression(
        email = email,
        reason = reason,
        bounceSubtype = "Undetermined",
        sourceMessageId = "postbox-msg-001",
        createdAt = Instant.parse("2026-05-12T10:00:00Z"),
    )

    @Test
    fun `GET requires PERM_MANAGE_EMAIL_SUPPRESSIONS — CLIENT denied`() {
        mockMvc.perform(get("/api/v1/admin/email-suppressions").with(mockUser(role = Role.CLIENT)))
            .andExpect(status().isForbidden)
    }

    @Test
    fun `GET requires PERM_MANAGE_EMAIL_SUPPRESSIONS — SUPPORT denied`() {
        // SUPPORT can read most admin surfaces (VIEW_*) but reactivation is reputationally
        // risky — explicitly gate to ADMIN+ via MANAGE_ permission.
        mockMvc.perform(get("/api/v1/admin/email-suppressions").with(mockUser(role = Role.SUPPORT)))
            .andExpect(status().isForbidden)
    }

    @Test
    fun `GET returns paginated list newest-first for ADMIN`() {
        val rows = listOf(sample("a@x"), sample("b@x", EmailSuppression.Reason.COMPLAINT))
        whenever(suppressionService.list(any<PageRequest>())).thenReturn(rows)

        mockMvc.perform(
            get("/api/v1/admin/email-suppressions")
                .param("page", "0").param("size", "50")
                .with(mockUser(role = Role.ADMIN, userId = adminId)),
        )
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.success").value(true))
            .andExpect(jsonPath("$.data[0].email").value("a@x"))
            .andExpect(jsonPath("$.data[0].reason").value("HARD_BOUNCE"))
            .andExpect(jsonPath("$.data[1].reason").value("COMPLAINT"))

        verify(suppressionService).list(argThat<PageRequest> {
            // Sort.Direction.DESC on createdAt; oversize clamp not triggered here.
            sort.getOrderFor("createdAt")?.isDescending == true
        })
    }

    @Test
    fun `GET clamps oversized size param to 200`() {
        whenever(suppressionService.list(any<PageRequest>())).thenReturn(emptyList())

        mockMvc.perform(
            get("/api/v1/admin/email-suppressions")
                .param("size", "10000")
                .with(mockUser(role = Role.ADMIN, userId = adminId)),
        ).andExpect(status().isOk)

        verify(suppressionService).list(argThat<PageRequest> { pageSize == 200 })
    }

    @Test
    fun `DELETE reactivate — ADMIN succeeds + audit`() {
        val email = "Reactivate@Example.com"
        val normalised = "reactivate@example.com"
        val row = sample(normalised, EmailSuppression.Reason.HARD_BOUNCE)
        whenever(suppressionService.reactivate(email)).thenReturn(row)

        mockMvc.perform(
            delete("/api/v1/admin/email-suppressions/{email}", email)
                .with(mockUser(role = Role.ADMIN, userId = adminId)),
        )
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.success").value(true))

        verify(suppressionService).reactivate(email)
        verify(auditService).log(
            action = eq("EMAIL_SUPPRESSION_REACTIVATED"),
            actorId = eq(adminId),
            entityType = eq("EMAIL_SUPPRESSION"),
            entityId = eq(normalised),
            metadata = argThat<String> { contains("\"reason\":\"HARD_BOUNCE\"") && contains("\"bounceSubtype\":\"Undetermined\"") },
            ipAddress = anyOrNull(),
            userAgent = anyOrNull(),
            reason = anyOrNull(),
            requestId = anyOrNull(),
        )
    }

    @Test
    fun `DELETE reactivate — bounceSubtype with quote does NOT corrupt audit JSON`() {
        // Postbox-supplied bounceSubtype is stored verbatim (no V45 character constraint).
        // Hand-rolled JSON interpolation would let an attacker inject arbitrary metadata
        // fields. We use ObjectMapper to serialise — verify the quote is properly escaped
        // and the resulting JSON is parseable + has the original value intact.
        val email = "quote-bounce@example.com"
        val poisoned = """Undetermined" , "injected":"true"""
        val row = sample(email, EmailSuppression.Reason.HARD_BOUNCE).let {
            EmailSuppression(
                email = it.email, reason = it.reason,
                bounceSubtype = poisoned,
                sourceMessageId = it.sourceMessageId, createdAt = it.createdAt,
            )
        }
        whenever(suppressionService.reactivate(email)).thenReturn(row)

        mockMvc.perform(
            delete("/api/v1/admin/email-suppressions/{email}", email)
                .with(mockUser(role = Role.ADMIN, userId = adminId)),
        ).andExpect(status().isOk)

        verify(auditService).log(
            action = eq("EMAIL_SUPPRESSION_REACTIVATED"),
            actorId = eq(adminId),
            entityType = eq("EMAIL_SUPPRESSION"),
            entityId = eq(email),
            metadata = argThat<String> {
                // Must parse cleanly. If the quote escaped raw, this throws.
                val parsed = tools.jackson.databind.json.JsonMapper.builder().build().readTree(this)
                parsed["bounceSubtype"]?.asText() == poisoned &&
                    parsed["injected"] == null && // must NOT have leaked into top-level
                    parsed["reason"]?.asText() == "HARD_BOUNCE"
            },
            ipAddress = anyOrNull(),
            userAgent = anyOrNull(),
            reason = anyOrNull(),
            requestId = anyOrNull(),
        )
    }

    @Test
    fun `DELETE reactivate — 404 when email not in suppression list`() {
        whenever(suppressionService.reactivate("notlisted@example.com")).thenReturn(null)

        mockMvc.perform(
            delete("/api/v1/admin/email-suppressions/{email}", "notlisted@example.com")
                .with(mockUser(role = Role.ADMIN, userId = adminId)),
        ).andExpect(status().isNotFound)

        verify(auditService, never()).log(any(), anyOrNull(), anyOrNull(), anyOrNull(), anyOrNull(), anyOrNull(), anyOrNull(), anyOrNull(), anyOrNull())
    }

    @Test
    fun `DELETE reactivate — CLIENT forbidden`() {
        mockMvc.perform(
            delete("/api/v1/admin/email-suppressions/{email}", "x@y")
                .with(mockUser(role = Role.CLIENT)),
        ).andExpect(status().isForbidden)

        verify(suppressionService, never()).reactivate(any())
    }

    @Test
    fun `DELETE reactivate — SUPPORT forbidden`() {
        mockMvc.perform(
            delete("/api/v1/admin/email-suppressions/{email}", "x@y")
                .with(mockUser(role = Role.SUPPORT)),
        ).andExpect(status().isForbidden)

        verify(suppressionService, never()).reactivate(any())
    }
}
