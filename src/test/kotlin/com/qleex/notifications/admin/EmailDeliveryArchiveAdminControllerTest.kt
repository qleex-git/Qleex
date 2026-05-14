package com.qleex.notifications.admin

import com.qleex.TestSecurityArgumentResolver
import com.qleex.audit.AuditService
import com.qleex.common.exception.NotFoundException
import com.qleex.mockUser
import com.qleex.notifications.entity.NotificationDelivery
import com.qleex.notifications.enums.DeliveryStatus
import com.qleex.notifications.enums.NotificationChannel
import com.qleex.security.JwtAuthFilter
import com.qleex.security.JwtService
import com.qleex.security.RateLimitFilter
import com.qleex.testUser
import com.qleex.users.enums.Role
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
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
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.content
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.header
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import java.util.UUID

/**
 * PR-24 §13.2 — email-version archive admin endpoint. Pins:
 *
 *  - PERM gating: VIEW_EMAIL_DELIVERIES required (CLIENT/MASTER denied;
 *    SUPPORT allowed — first-line support self-serves customer questions)
 *  - 404 when delivery row missing (audit must NOT fire)
 *  - 200 JSON with full metadata + bodies (single round-trip; no
 *    paginated body retrieval)
 *  - 200 raw text/html for the preview endpoint with sandbox CSP +
 *    nosniff content-type-options + private no-store cache headers
 *    (template-regression scripts can't pwn the operator session)
 *  - Audit row written for every access (PII-protection: rendered body
 *    can carry recipient names, booking details, payment amounts)
 *  - 200 + empty body when html_body is null (SMS row OR SKIPPED EMAIL),
 *    not 404 — distinguishes "no delivery" from "no html persisted"
 */
@WebMvcTest(EmailDeliveryArchiveAdminController::class)
@AutoConfigureMockMvc(addFilters = false)
@Import(TestSecurityArgumentResolver::class)
class EmailDeliveryArchiveAdminControllerTest {

    @Autowired lateinit var mockMvc: MockMvc

    @MockitoBean lateinit var archiveService: EmailDeliveryArchiveService

    @MockitoBean lateinit var auditService: AuditService

    @MockitoBean lateinit var jwtService: JwtService

    @MockitoBean lateinit var jwtAuthFilter: JwtAuthFilter

    @MockitoBean lateinit var rateLimitFilter: RateLimitFilter

    private val supportId = UUID.fromString("00000000-0000-0000-0000-0000000000a0")
    private val deliveryId = UUID.fromString("11111111-1111-1111-1111-111111111111")

    private fun fakeDelivery(
        id: UUID = deliveryId,
        recipient: String = "user@example.com",
        htmlBody: String? = "<p>Здравствуйте</p>",
        plainBody: String? = "Здравствуйте",
    ) = NotificationDelivery(
        outboxEventId = UUID.randomUUID(),
        user = testUser(id = UUID.randomUUID()),
        channel = NotificationChannel.EMAIL,
        eventType = "BOOKING_CONFIRMED",
        recipient = recipient,
        id = id,
    ).also {
        it.subject = "Запись подтверждена"
        it.htmlBody = htmlBody
        it.plainBody = plainBody
        it.status = DeliveryStatus.SENT
    }

    @Test
    fun `GET requires PERM_VIEW_EMAIL_DELIVERIES — CLIENT denied`() {
        mockMvc.perform(get("/api/v1/admin/email-deliveries/$deliveryId").with(mockUser(role = Role.CLIENT)))
            .andExpect(status().isForbidden)
    }

    @Test
    fun `GET requires PERM_VIEW_EMAIL_DELIVERIES — MASTER denied`() {
        mockMvc.perform(get("/api/v1/admin/email-deliveries/$deliveryId").with(mockUser(role = Role.MASTER)))
            .andExpect(status().isForbidden)
    }

    @Test
    fun `GET 200 — SUPPORT can read delivery metadata + bodies, Cache-Control no-store, audit metadata via ObjectMapper`() {
        whenever(archiveService.findById(deliveryId)).thenReturn(fakeDelivery())

        mockMvc.perform(get("/api/v1/admin/email-deliveries/$deliveryId").with(mockUser(userId = supportId, role = Role.SUPPORT)))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.success").value(true))
            .andExpect(jsonPath("$.data.id").value(deliveryId.toString()))
            .andExpect(jsonPath("$.data.recipient").value("user@example.com"))
            .andExpect(jsonPath("$.data.subject").value("Запись подтверждена"))
            .andExpect(jsonPath("$.data.htmlBody").value("<p>Здравствуйте</p>"))
            .andExpect(jsonPath("$.data.status").value("SENT"))
            // PR-24 review-fix MED-2: PII body must not be cached.
            .andExpect(header().string("Cache-Control", "no-store"))

        // Audit row written — every access logged for PII-protection.
        // PR-24 review-fix MED-1: metadata JSON serialised via
        // ObjectMapper (matches PostboxSimulateController's pattern).
        verify(auditService).log(
            action = eq("EMAIL_DELIVERY_VIEWED"),
            actorId = eq(supportId),
            entityType = eq("EMAIL_DELIVERY"),
            entityId = eq(deliveryId.toString()),
            metadata = eq("{\"accessType\":\"metadata\"}"),
            ipAddress = anyOrNull(),
            userAgent = anyOrNull(),
            reason = anyOrNull(),
            requestId = anyOrNull(),
        )
    }

    @Test
    fun `GET 200 — sensitive-template body is REDACTED in JSON DTO (PR-24 review-fix MED-4)`() {
        // OTP / magic-link / verify-link templates contain LIVE secrets
        // (OTP digits, single-use tokens). A SUPPORT user with the body
        // could impersonate the user during the OTP TTL window. Pin
        // that the body fields return the redaction sentinel for the
        // sensitive set, while metadata stays visible.
        val otpDelivery = fakeDelivery(
            htmlBody = "<p>Your code: 634892</p>",
            plainBody = "Your code: 634892",
        ).also { it.eventType.let { _ -> }; }
        // Override eventType — fakeDelivery defaults to BOOKING_CONFIRMED.
        val sensitiveDelivery = NotificationDelivery(
            outboxEventId = UUID.randomUUID(),
            user = testUser(id = UUID.randomUUID()),
            channel = NotificationChannel.EMAIL,
            eventType = "OTP",
            recipient = "user@example.com",
            id = deliveryId,
        ).also {
            it.subject = "OTP code"
            it.htmlBody = "<p>Your code: 634892</p>"
            it.plainBody = "Your code: 634892"
            it.status = DeliveryStatus.SENT
        }
        whenever(archiveService.findById(deliveryId)).thenReturn(sensitiveDelivery)

        mockMvc.perform(get("/api/v1/admin/email-deliveries/$deliveryId").with(mockUser(userId = supportId, role = Role.SUPPORT)))
            .andExpect(status().isOk)
            // Subject + recipient + status + timestamps preserved — operator
            // can still answer "did the OTP go out at HH:MM".
            .andExpect(jsonPath("$.data.subject").value("OTP code"))
            .andExpect(jsonPath("$.data.recipient").value("user@example.com"))
            .andExpect(jsonPath("$.data.status").value("SENT"))
            // BUT body fields are redacted — operator cannot read the OTP digits.
            .andExpect(jsonPath("$.data.htmlBody").value(org.hamcrest.Matchers.containsString("[redacted")))
            .andExpect(jsonPath("$.data.plainBody").value(org.hamcrest.Matchers.containsString("[redacted")))
            // Live OTP digits MUST NOT appear anywhere in the response.
            .andExpect(content().string(org.hamcrest.Matchers.not(org.hamcrest.Matchers.containsString("634892"))))
    }

    @Test
    fun `GET 404 when delivery row not found, audit does NOT fire`() {
        doThrow(NotFoundException("No notification_delivery row for id='$deliveryId'"))
            .whenever(archiveService).findById(deliveryId)

        mockMvc.perform(get("/api/v1/admin/email-deliveries/$deliveryId").with(mockUser(userId = supportId, role = Role.SUPPORT)))
            .andExpect(status().isNotFound)

        verify(auditService, never()).log(eq("EMAIL_DELIVERY_VIEWED"), any(), any(), any(), any(), anyOrNull(), anyOrNull(), anyOrNull(), anyOrNull())
    }

    @Test
    fun `GET preview html — returns raw text-html with strengthened CSP and nosniff headers`() {
        whenever(archiveService.findById(deliveryId)).thenReturn(fakeDelivery())

        mockMvc.perform(get("/api/v1/admin/email-deliveries/$deliveryId/preview.html").with(mockUser(userId = supportId, role = Role.SUPPORT)))
            .andExpect(status().isOk)
            .andExpect(content().contentTypeCompatibleWith("text/html"))
            .andExpect(content().string("<p>Здравствуйте</p>"))
            // PR-24 review-fix HIGH-2: combined-directive CSP. `sandbox`
            // sandboxes the origin in supporting browsers; `script-src
            // 'none'` blocks scripts even on Safari (whose top-level
            // sandbox CSP support is historically spotty); `frame-ancestors
            // 'none'` prevents iframe embedding (clickjacking).
            .andExpect(header().string("Content-Security-Policy", "sandbox; default-src 'none'; script-src 'none'; style-src 'unsafe-inline'; img-src data:; frame-ancestors 'none'"))
            .andExpect(header().string("X-Content-Type-Options", "nosniff"))
            // PR-24 review-fix LOW-2: trimmed to no-store; `private` was
            // redundant per RFC 9111 §5.2.2.5.
            .andExpect(header().string("Cache-Control", "no-store"))

        // Audit metadata distinguishes preview from JSON-metadata access.
        verify(auditService).log(
            action = eq("EMAIL_DELIVERY_VIEWED"),
            actorId = eq(supportId),
            entityType = eq("EMAIL_DELIVERY"),
            entityId = eq(deliveryId.toString()),
            metadata = eq("{\"accessType\":\"preview_html\"}"),
            ipAddress = anyOrNull(),
            userAgent = anyOrNull(),
            reason = anyOrNull(),
            requestId = anyOrNull(),
        )
    }

    @Test
    fun `GET preview html — 200 with empty body when html_body is null (SMS row or SKIPPED EMAIL)`() {
        // Distinguish "delivery exists but no html persisted" (200 empty)
        // from "delivery not found" (404). Operators viewing the preview
        // for an SMS row or a SKIPPED EMAIL should see an empty page,
        // not a confusing 404.
        whenever(archiveService.findById(deliveryId)).thenReturn(fakeDelivery(htmlBody = null))

        mockMvc.perform(get("/api/v1/admin/email-deliveries/$deliveryId/preview.html").with(mockUser(userId = supportId, role = Role.SUPPORT)))
            .andExpect(status().isOk)
            .andExpect(content().string(""))
    }
}
