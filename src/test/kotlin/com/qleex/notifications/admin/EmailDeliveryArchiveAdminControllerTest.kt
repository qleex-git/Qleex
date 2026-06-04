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
    @MockitoBean lateinit var staffIpAllowlistFilter: com.qleex.security.StaffIpAllowlistFilter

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
    fun `GET diff — PERM gating — CLIENT denied`() {
        mockMvc.perform(
            get("/api/v1/admin/email-deliveries/diff?left=$deliveryId&right=$deliveryId")
                .with(mockUser(role = Role.CLIENT)),
        ).andExpect(status().isForbidden)
    }

    @Test
    fun `GET diff — PERM gating — MASTER denied`() {
        // Pin MASTER deny alongside CLIENT (PR-25 review-fix MED-1).
        // Role.MASTER carries emptySet() of permissions today, so the
        // class-level @PreAuthorize denies it. This test catches the
        // accidental future grant of a broad MASTER permission that
        // would silently include VIEW_EMAIL_DELIVERIES.
        mockMvc.perform(
            get("/api/v1/admin/email-deliveries/diff?left=$deliveryId&right=$deliveryId")
                .with(mockUser(role = Role.MASTER)),
        ).andExpect(status().isForbidden)
    }

    @Test
    fun `GET diff — left == right is allowed (decision pinned by PR-25 review MED-2)`() {
        // The diff endpoint is a thin transport layer; the visual diff is
        // computed in the operator UI. Comparing a delivery to itself is a
        // legal-but-pointless query (equivalent to two GET /{id} calls).
        // We allow it deliberately rather than 400-ing — the alternative
        // would force the UI to dedupe before calling, with zero safety
        // gain. Audit row still fires with leftId == rightId so the
        // forensic trail captures even silly diffs.
        whenever(archiveService.findById(deliveryId)).thenReturn(fakeDelivery(id = deliveryId))

        mockMvc.perform(
            get("/api/v1/admin/email-deliveries/diff?left=$deliveryId&right=$deliveryId")
                .with(mockUser(userId = supportId, role = Role.SUPPORT)),
        )
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.data.left.id").value(deliveryId.toString()))
            .andExpect(jsonPath("$.data.right.id").value(deliveryId.toString()))

        verify(auditService).log(
            action = eq("EMAIL_DELIVERY_DIFFED"),
            actorId = eq(supportId),
            entityType = eq("EMAIL_DELIVERY"),
            entityId = eq(deliveryId.toString()),
            metadata = eq("{\"leftId\":\"$deliveryId\",\"rightId\":\"$deliveryId\"}"),
            ipAddress = anyOrNull(),
            userAgent = anyOrNull(),
            reason = anyOrNull(),
            requestId = anyOrNull(),
        )
    }

    @Test
    fun `GET diff — 400 when left query param is missing (PR-25 review-fix HIGH-1 — was 500)`() {
        // Before PR-25 review-fix, MissingServletRequestParameterException
        // fell through to GlobalExceptionHandler.handleGeneral and surfaced
        // as an opaque 500 "Internal server error". Now handled explicitly
        // → 400 with the missing parameter name in the message.
        mockMvc.perform(
            get("/api/v1/admin/email-deliveries/diff?right=$deliveryId")
                .with(mockUser(userId = supportId, role = Role.SUPPORT)),
        )
            .andExpect(status().isBadRequest)
            .andExpect(jsonPath("$.success").value(false))
            .andExpect(jsonPath("$.error").value(org.hamcrest.Matchers.containsString("left")))
    }

    @Test
    fun `GET diff — 200 returns both deliveries with shared redaction logic (PR-25)`() {
        val leftId = UUID.fromString("aaaaaaaa-1111-1111-1111-111111111111")
        val rightId = UUID.fromString("bbbbbbbb-2222-2222-2222-222222222222")
        whenever(archiveService.findById(leftId)).thenReturn(
            fakeDelivery(id = leftId, htmlBody = "<p>Left body</p>"),
        )
        whenever(archiveService.findById(rightId)).thenReturn(
            fakeDelivery(id = rightId, htmlBody = "<p>Right body</p>"),
        )

        mockMvc.perform(
            get("/api/v1/admin/email-deliveries/diff?left=$leftId&right=$rightId")
                .with(mockUser(userId = supportId, role = Role.SUPPORT)),
        )
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.success").value(true))
            .andExpect(jsonPath("$.data.left.id").value(leftId.toString()))
            .andExpect(jsonPath("$.data.left.htmlBody").value("<p>Left body</p>"))
            .andExpect(jsonPath("$.data.right.id").value(rightId.toString()))
            .andExpect(jsonPath("$.data.right.htmlBody").value("<p>Right body</p>"))
            // Same Cache-Control as the single-row GET — same PII surface.
            .andExpect(header().string("Cache-Control", "no-store"))

        // Audit row carries BOTH ids in metadata so a forensic query
        // can find diffs touching a specific delivery on either side
        // via the metadata JSONB column.
        verify(auditService).log(
            action = eq("EMAIL_DELIVERY_DIFFED"),
            actorId = eq(supportId),
            entityType = eq("EMAIL_DELIVERY"),
            entityId = eq(leftId.toString()),
            metadata = eq("{\"leftId\":\"$leftId\",\"rightId\":\"$rightId\"}"),
            ipAddress = anyOrNull(),
            userAgent = anyOrNull(),
            reason = anyOrNull(),
            requestId = anyOrNull(),
        )
    }

    @Test
    fun `GET diff — sensitive-template body REDACTED on BOTH sides (PR-25 — can't bypass redaction via diff)`() {
        // Critical: an operator must not be able to bypass MED-4 redaction
        // by diffing an OTP row against a non-sensitive row. The OTP
        // row's body must come back redacted regardless of what the
        // other side is.
        val otpId = UUID.fromString("cccccccc-3333-3333-3333-333333333333")
        val bookingId = UUID.fromString("dddddddd-4444-4444-4444-444444444444")
        val otpDelivery = NotificationDelivery(
            outboxEventId = UUID.randomUUID(),
            user = testUser(id = UUID.randomUUID()),
            channel = NotificationChannel.EMAIL,
            eventType = "OTP",
            recipient = "user@example.com",
            id = otpId,
        ).also {
            it.subject = "Your OTP"
            it.htmlBody = "<p>Code: 999111</p>"
            it.plainBody = "Code: 999111"
            it.status = DeliveryStatus.SENT
        }
        whenever(archiveService.findById(otpId)).thenReturn(otpDelivery)
        whenever(archiveService.findById(bookingId)).thenReturn(
            fakeDelivery(id = bookingId, htmlBody = "<p>Booking confirmed</p>"),
        )

        mockMvc.perform(
            get("/api/v1/admin/email-deliveries/diff?left=$otpId&right=$bookingId")
                .with(mockUser(userId = supportId, role = Role.SUPPORT)),
        )
            .andExpect(status().isOk)
            // OTP body redacted on the left.
            .andExpect(jsonPath("$.data.left.htmlBody").value(org.hamcrest.Matchers.containsString("[redacted")))
            // Non-sensitive body comes through unredacted on the right.
            .andExpect(jsonPath("$.data.right.htmlBody").value("<p>Booking confirmed</p>"))
            // Live OTP digits MUST NOT appear anywhere in the response.
            .andExpect(content().string(org.hamcrest.Matchers.not(org.hamcrest.Matchers.containsString("999111"))))
    }

    @Test
    fun `GET diff — 404 when LEFT id missing (audit must NOT fire)`() {
        val missing = UUID.fromString("eeeeeeee-5555-5555-5555-555555555555")
        doThrow(NotFoundException("missing"))
            .whenever(archiveService).findById(missing)
        // Right doesn't matter — left throws first.

        mockMvc.perform(
            get("/api/v1/admin/email-deliveries/diff?left=$missing&right=$deliveryId")
                .with(mockUser(userId = supportId, role = Role.SUPPORT)),
        ).andExpect(status().isNotFound)

        verify(auditService, never()).log(eq("EMAIL_DELIVERY_DIFFED"), any(), any(), any(), any(), anyOrNull(), anyOrNull(), anyOrNull(), anyOrNull())
    }

    @Test
    fun `GET diff — 404 when RIGHT id missing (audit must NOT fire — left lookup succeeded)`() {
        val present = UUID.fromString("ffffffff-6666-6666-6666-666666666666")
        val missing = UUID.fromString("00000000-7777-7777-7777-777777777777")
        whenever(archiveService.findById(present)).thenReturn(fakeDelivery(id = present))
        doThrow(NotFoundException("missing"))
            .whenever(archiveService).findById(missing)

        mockMvc.perform(
            get("/api/v1/admin/email-deliveries/diff?left=$present&right=$missing")
                .with(mockUser(userId = supportId, role = Role.SUPPORT)),
        ).andExpect(status().isNotFound)

        // Audit MUST NOT fire even though the left lookup succeeded —
        // the diff is an atomic operation; partial success is still a
        // failure for audit purposes.
        verify(auditService, never()).log(eq("EMAIL_DELIVERY_DIFFED"), any(), any(), any(), any(), anyOrNull(), anyOrNull(), anyOrNull(), anyOrNull())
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
