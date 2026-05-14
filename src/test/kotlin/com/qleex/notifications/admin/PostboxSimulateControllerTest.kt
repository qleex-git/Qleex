package com.qleex.notifications.admin

import com.qleex.TestSecurityArgumentResolver
import com.qleex.audit.AuditService
import com.qleex.common.exception.NotFoundException
import com.qleex.mockUser
import com.qleex.security.JwtAuthFilter
import com.qleex.security.JwtService
import com.qleex.security.RateLimitFilter
import com.qleex.users.enums.Role
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.doThrow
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
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import java.time.Instant
import java.util.UUID

/**
 * PR-23 §13.6 — admin Postbox event simulator. Pins:
 *
 *  - PERM gating: SIMULATE_POSTBOX_EVENT required (CLIENT/SUPPORT/MASTER denied)
 *  - Delivery-row sanity check: 404 when providerMessageId doesn't exist
 *  - Event-type whitelist: 400 when type isn't one of the 8 supported
 *  - Dispatcher invoked with the right keys + body shape
 *  - Audit row written for every successful simulation (forensic trail)
 *  - Idempotency: dedup-replay returns 200 silently (matches real-webhook
 *    behaviour, not 500-on-DataIntegrityViolation)
 */
@WebMvcTest(PostboxSimulateController::class)
@AutoConfigureMockMvc(addFilters = false)
@Import(TestSecurityArgumentResolver::class)
class PostboxSimulateControllerTest {

    @Autowired lateinit var mockMvc: MockMvc

    @MockitoBean lateinit var simulateService: PostboxSimulateService

    @MockitoBean lateinit var auditService: AuditService

    @MockitoBean lateinit var jwtService: JwtService

    @MockitoBean lateinit var jwtAuthFilter: JwtAuthFilter

    @MockitoBean lateinit var rateLimitFilter: RateLimitFilter

    private val adminId = UUID.fromString("00000000-0000-0000-0000-0000000000a0")
    private val fixedNow = Instant.parse("2026-05-15T12:00:00Z")

    private fun simulateBody(messageId: String = "postbox-msg-007", eventType: String = "Bounce") =
        """{"providerMessageId":"$messageId","eventType":"$eventType"}"""

    @Test
    fun `POST requires PERM_SIMULATE_POSTBOX_EVENT — CLIENT denied`() {
        mockMvc.perform(
            post("/api/v1/admin/postbox/simulate-event")
                .contentType(MediaType.APPLICATION_JSON)
                .content(simulateBody())
                .with(mockUser(role = Role.CLIENT)),
        ).andExpect(status().isForbidden)
    }

    @Test
    fun `POST requires PERM_SIMULATE_POSTBOX_EVENT — SUPPORT denied`() {
        // Reading the dangerous-write scope: simulating an event mutates real
        // delivery state. SUPPORT staff can investigate but not mutate.
        mockMvc.perform(
            post("/api/v1/admin/postbox/simulate-event")
                .contentType(MediaType.APPLICATION_JSON)
                .content(simulateBody())
                .with(mockUser(userId = adminId, role = Role.SUPPORT)),
        ).andExpect(status().isForbidden)
    }

    @Test
    fun `POST 400 when eventType not in whitelist`() {
        mockMvc.perform(
            post("/api/v1/admin/postbox/simulate-event")
                .contentType(MediaType.APPLICATION_JSON)
                .content(simulateBody(eventType = "Reanimate")) // not a real Postbox event
                .with(mockUser(userId = adminId, role = Role.ADMIN)),
        ).andExpect(status().is4xxClientError)
        verify(simulateService, never()).simulate(any(), any(), anyOrNull(), any())
    }

    @Test
    fun `POST 404 when providerMessageId has no notification_delivery row`() {
        // PR-23 service contract: throws NotFoundException → controller's
        // GlobalExceptionHandler returns 404.
        doThrow(NotFoundException("No notification_delivery row for providerMessageId='ghost-msg'."))
            .whenever(simulateService).simulate(eq("ghost-msg"), any(), anyOrNull(), any())

        mockMvc.perform(
            post("/api/v1/admin/postbox/simulate-event")
                .contentType(MediaType.APPLICATION_JSON)
                .content(simulateBody(messageId = "ghost-msg"))
                .with(mockUser(userId = adminId, role = Role.ADMIN)),
        ).andExpect(status().isNotFound)
        // Audit must NOT fire — service threw before reaching the audit
        // call site in the controller.
        verify(auditService, never()).log(eq("POSTBOX_EVENT_SIMULATED"), any(), any(), any(), any(), anyOrNull(), anyOrNull(), anyOrNull(), anyOrNull())
    }

    @Test
    fun `POST 200 — Bounce simulation calls service + writes audit row`() {
        val messageId = "postbox-msg-007"
        val recipient = "client@example.com"
        whenever(simulateService.simulate(eq(messageId), eq("Bounce"), anyOrNull(), any()))
            .thenReturn(PostboxSimulateService.SimulateResult(recipient, fixedNow, dedupHit = false))

        mockMvc.perform(
            post("/api/v1/admin/postbox/simulate-event")
                .contentType(MediaType.APPLICATION_JSON)
                .content(simulateBody(messageId = messageId, eventType = "Bounce"))
                .with(mockUser(userId = adminId, role = Role.ADMIN)),
        ).andExpect(status().isOk)

        verify(simulateService).simulate(eq(messageId), eq("Bounce"), anyOrNull(), any())
        // Audit row written with the actor, target, and recipient.
        val metadataCap = argumentCaptor<String>()
        verify(auditService).log(
            action = eq("POSTBOX_EVENT_SIMULATED"),
            actorId = eq(adminId),
            entityType = eq("EMAIL_DELIVERY"),
            entityId = eq(messageId),
            metadata = metadataCap.capture(),
            ipAddress = anyOrNull(),
            userAgent = anyOrNull(),
            reason = anyOrNull(),
            requestId = anyOrNull(),
        )
        // Audit metadata JSON carries the eventType + recipient + dedupHit
        // so a forensic query on `audit_events WHERE entityId='postbox-msg-007'`
        // surfaces what the operator simulated.
        val metadata = metadataCap.firstValue
        assertContains(metadata, "\"eventType\":\"Bounce\"")
        assertContains(metadata, "\"recipient\":\"$recipient\"")
        assertContains(metadata, "\"dedupHit\":false")
    }

    @Test
    fun `POST 200 — Delivery simulation also routes through the service`() {
        val messageId = "postbox-msg-008"
        whenever(simulateService.simulate(eq(messageId), eq("Delivery"), anyOrNull(), any()))
            .thenReturn(PostboxSimulateService.SimulateResult("user@example.com", fixedNow, dedupHit = false))

        mockMvc.perform(
            post("/api/v1/admin/postbox/simulate-event")
                .contentType(MediaType.APPLICATION_JSON)
                .content(simulateBody(messageId = messageId, eventType = "Delivery"))
                .with(mockUser(userId = adminId, role = Role.ADMIN)),
        ).andExpect(status().isOk)

        verify(simulateService).simulate(eq(messageId), eq("Delivery"), anyOrNull(), any())
    }

    @Test
    fun `POST 200 — duplicate eventKey returns success silently with dedupHit=true in audit`() {
        val messageId = "postbox-msg-009"
        // Service swallows the DataIntegrityViolationException internally
        // and returns dedupHit=true. Controller's audit metadata
        // captures the dedup-hit so an operator inspecting the audit
        // trail sees that the simulation was a no-op replay.
        whenever(simulateService.simulate(eq(messageId), eq("Bounce"), anyOrNull(), any()))
            .thenReturn(PostboxSimulateService.SimulateResult("user@example.com", fixedNow, dedupHit = true))

        mockMvc.perform(
            post("/api/v1/admin/postbox/simulate-event")
                .contentType(MediaType.APPLICATION_JSON)
                .content(simulateBody(messageId = messageId, eventType = "Bounce"))
                .with(mockUser(userId = adminId, role = Role.ADMIN)),
        ).andExpect(status().isOk)

        val metadataCap = argumentCaptor<String>()
        verify(auditService).log(
            action = eq("POSTBOX_EVENT_SIMULATED"),
            actorId = any(), entityType = any(), entityId = any(),
            metadata = metadataCap.capture(),
            ipAddress = anyOrNull(), userAgent = anyOrNull(),
            reason = anyOrNull(), requestId = anyOrNull(),
        )
        assertContains(metadataCap.firstValue, "\"dedupHit\":true")
    }

    private fun assertContains(haystack: String, needle: String) =
        org.junit.jupiter.api.Assertions.assertTrue(
            haystack.contains(needle),
            "Expected '$needle' inside: $haystack",
        )
}
