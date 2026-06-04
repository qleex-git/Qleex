package com.qleex.notifications.admin

import com.qleex.TestSecurityArgumentResolver
import com.qleex.audit.AuditService
import com.qleex.common.exception.BusinessRuleException
import com.qleex.common.exception.NotFoundException
import com.qleex.mockUser
import com.qleex.notifications.delivery.DeliveryResult
import com.qleex.notifications.enums.FailureClass
import com.qleex.security.JwtAuthFilter
import com.qleex.security.JwtService
import com.qleex.security.RateLimitFilter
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
import org.springframework.http.MediaType
import org.springframework.test.context.bean.override.mockito.MockitoBean
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.header
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import tools.jackson.databind.json.JsonMapper
import java.util.UUID

/**
 * PR-26 §13.7 — operator-initiated send-from-template tool. Pins:
 *
 *  - PERM gating: SEND_AD_HOC_EMAIL required, ADMIN+ only
 *    (CLIENT/MASTER/SUPPORT denied — SUPPORT explicitly excluded
 *    despite holding VIEW_EMAIL_DELIVERIES on the read endpoint;
 *    the broader send surface is too dangerous for first-line
 *    agents).
 *  - DANGEROUS contract: request DTO has a `reason` field
 *    (StaffEndpointSecurityTest enforces reflectively).
 *  - 200 happy path: service called, audit row written with masked
 *    recipient email + cardinality-only model metadata + reason.
 *  - 200 on Failed result still audits with status=FAILED +
 *    failureReason (kill-switch / suppression both go through
 *    DeliveryResult.Failed; the operator should see the row).
 *  - 404 on missing recipient (audit MUST NOT fire — partial
 *    failure semantics from PR-25).
 *  - 409 on user without verified email (audit MUST NOT fire).
 *  - Cache-Control: no-store (response can echo failure messages
 *    that include recipient address fragments via provider error).
 *  - PII discipline: full recipient email NEVER appears in audit
 *    metadata, only the masked form.
 */
@WebMvcTest(EmailAdHocSendController::class)
@AutoConfigureMockMvc(addFilters = false)
@Import(TestSecurityArgumentResolver::class)
class EmailAdHocSendControllerTest {

    @Autowired lateinit var mockMvc: MockMvc

    @MockitoBean lateinit var sendService: EmailAdHocSendService

    @MockitoBean lateinit var auditService: AuditService

    @MockitoBean lateinit var jwtService: JwtService

    @MockitoBean lateinit var jwtAuthFilter: JwtAuthFilter

    @MockitoBean lateinit var rateLimitFilter: RateLimitFilter
    @MockitoBean lateinit var staffIpAllowlistFilter: com.qleex.security.StaffIpAllowlistFilter

    private val adminId = UUID.fromString("00000000-0000-0000-0000-0000000000aa")
    private val recipientId = UUID.fromString("11111111-2222-3333-4444-555555555555")
    private val deliveryId = UUID.fromString("99999999-8888-7777-6666-555555555555")

    // Project uses tools.jackson (Jackson 3); the default builder picks up
    // KotlinModule via SPI, matching the convention in other test classes
    // (CsvExportServiceTest, BookingServiceTest).
    private val mapper: JsonMapper = JsonMapper.builder().build()

    private fun reqBody(
        templateId: String = "booking-confirmed",
        recipientUserId: UUID = recipientId,
        model: Map<String, Any?> = mapOf("name" to "Анна", "service" to "Маникюр"),
        locale: String? = null,
        reason: String? = "user reported missing original",
    ): String = mapper.writeValueAsString(
        SendFromTemplateRequest(
            templateId = templateId,
            recipientUserId = recipientUserId,
            model = model,
            locale = locale,
            reason = reason,
        ),
    )

    private fun fakeOutcome(
        result: DeliveryResult = DeliveryResult.Sent(providerMessageId = "postbox-msg-123"),
    ) = EmailAdHocSendService.SendOutcome(
        deliveryId = deliveryId,
        result = result,
        recipientEmail = "anna@example.com",
        resolvedLocale = java.util.Locale.forLanguageTag("ru"),
    )

    @Test
    fun `POST send-from-template — PERM gating — CLIENT denied`() {
        mockMvc.perform(
            post("/api/v1/admin/email-deliveries/send-from-template")
                .with(mockUser(role = Role.CLIENT))
                .contentType(MediaType.APPLICATION_JSON)
                .content(reqBody()),
        ).andExpect(status().isForbidden)
    }

    @Test
    fun `POST send-from-template — PERM gating — MASTER denied`() {
        mockMvc.perform(
            post("/api/v1/admin/email-deliveries/send-from-template")
                .with(mockUser(role = Role.MASTER))
                .contentType(MediaType.APPLICATION_JSON)
                .content(reqBody()),
        ).andExpect(status().isForbidden)
    }

    @Test
    fun `POST send-from-template — PERM gating — SUPPORT denied (intentional — too broad for first-line agents)`() {
        // Critical pin: SUPPORT carries VIEW_EMAIL_DELIVERIES on the
        // read endpoints from PR-24, but MUST NOT carry SEND_AD_HOC_EMAIL.
        // The "any template + any model + any user" surface is phishing-
        // shaped even with audit logging. Revoking this in a future
        // RolePermissions edit would silently widen the dangerous-write
        // surface; this test catches it.
        mockMvc.perform(
            post("/api/v1/admin/email-deliveries/send-from-template")
                .with(mockUser(role = Role.SUPPORT))
                .contentType(MediaType.APPLICATION_JSON)
                .content(reqBody()),
        ).andExpect(status().isForbidden)
    }

    @Test
    fun `POST send-from-template — 200 happy path — ADMIN can send, audit captures masked email + cardinality-only model + reason`() {
        whenever(sendService.sendFromTemplate(
            templateId = eq("booking-confirmed"),
            recipientUserId = eq(recipientId),
            model = any(),
            localeOverride = anyOrNull(),
        )).thenReturn(fakeOutcome())

        mockMvc.perform(
            post("/api/v1/admin/email-deliveries/send-from-template")
                .with(mockUser(userId = adminId, role = Role.ADMIN))
                .contentType(MediaType.APPLICATION_JSON)
                .content(reqBody(reason = "user reported missing booking confirm")),
        )
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.success").value(true))
            .andExpect(jsonPath("$.data.deliveryId").value(deliveryId.toString()))
            .andExpect(jsonPath("$.data.status").value("SENT"))
            .andExpect(jsonPath("$.data.failureReason").doesNotExist())
            // PII surface in failure messages → no-store on every send.
            .andExpect(header().string("Cache-Control", "no-store"))

        verify(auditService).log(
            action = eq("EMAIL_AD_HOC_SENT"),
            actorId = eq(adminId),
            // PR-26 review-fix LOW-2: entityType signals NO FK into
            // notification_deliveries (ad-hoc sends don't persist a row).
            entityType = eq("EMAIL_AD_HOC_DELIVERY"),
            entityId = eq(deliveryId.toString()),
            // Match metadata structurally rather than by exact JSON string —
            // ObjectMapper map ordering is insertion-order so the literal
            // form is stable, but a future field addition would break a
            // string match. Use a contains-style check.
            metadata = org.mockito.ArgumentMatchers.argThat { meta ->
                meta != null &&
                    meta.contains("\"templateId\":\"booking-confirmed\"") &&
                    // PII masked: full email "anna@example.com" MUST NOT appear,
                    // masked form (a***@example.com) MUST.
                    !meta.contains("anna@example.com") &&
                    meta.contains("a***@example.com") &&
                    // Cardinality only — model values "Анна" / "Маникюр"
                    // MUST NOT appear in the audit row.
                    !meta.contains("Анна") &&
                    !meta.contains("Маникюр") &&
                    meta.contains("\"modelKeyCount\":2") &&
                    meta.contains("\"status\":\"SENT\"") &&
                    meta.contains("\"recipientUserId\":\"$recipientId\"") &&
                    meta.contains("\"locale\":\"ru\"")
            },
            ipAddress = anyOrNull(),
            userAgent = anyOrNull(),
            // Operator-supplied reason on the dedicated audit column.
            reason = eq("user reported missing booking confirm"),
            requestId = anyOrNull(),
        )
    }

    @Test
    fun `POST send-from-template — 200 on Failed result still audits with failureReason`() {
        // Critical: kill-switched / suppressed sends return DeliveryResult.Failed
        // through the standard pipeline. The audit row MUST still fire so the
        // forensic trail captures the operator's attempt + the gate that
        // blocked it.
        whenever(sendService.sendFromTemplate(any(), any(), any(), anyOrNull()))
            .thenReturn(fakeOutcome(
                result = DeliveryResult.Failed(FailureClass.PERMANENT, "template kill-switched"),
            ))

        mockMvc.perform(
            post("/api/v1/admin/email-deliveries/send-from-template")
                .with(mockUser(userId = adminId, role = Role.ADMIN))
                .contentType(MediaType.APPLICATION_JSON)
                .content(reqBody()),
        )
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.data.status").value("FAILED"))
            .andExpect(jsonPath("$.data.failureReason").value("template kill-switched"))

        verify(auditService).log(
            action = eq("EMAIL_AD_HOC_SENT"),
            actorId = any(),
            entityType = any(),
            entityId = any(),
            metadata = org.mockito.ArgumentMatchers.argThat { meta ->
                meta != null &&
                    meta.contains("\"status\":\"FAILED\"") &&
                    meta.contains("\"failureReason\":\"template kill-switched\"")
            },
            ipAddress = anyOrNull(),
            userAgent = anyOrNull(),
            reason = anyOrNull(),
            requestId = anyOrNull(),
        )
    }

    @Test
    fun `POST send-from-template — 404 when recipient user missing (audit must NOT fire)`() {
        doThrow(NotFoundException("No user for id='$recipientId'"))
            .whenever(sendService).sendFromTemplate(any(), any(), any(), anyOrNull())

        mockMvc.perform(
            post("/api/v1/admin/email-deliveries/send-from-template")
                .with(mockUser(userId = adminId, role = Role.ADMIN))
                .contentType(MediaType.APPLICATION_JSON)
                .content(reqBody()),
        ).andExpect(status().isNotFound)

        verify(auditService, never()).log(eq("EMAIL_AD_HOC_SENT"), any(), any(), any(), any(), anyOrNull(), anyOrNull(), anyOrNull(), anyOrNull())
    }

    @Test
    fun `POST send-from-template — 409 when user has no verified email (audit must NOT fire)`() {
        doThrow(BusinessRuleException("User '$recipientId' has no verified EMAIL identity — cannot send ad-hoc email"))
            .whenever(sendService).sendFromTemplate(any(), any(), any(), anyOrNull())

        mockMvc.perform(
            post("/api/v1/admin/email-deliveries/send-from-template")
                .with(mockUser(userId = adminId, role = Role.ADMIN))
                .contentType(MediaType.APPLICATION_JSON)
                .content(reqBody()),
        ).andExpect(status().isConflict)

        verify(auditService, never()).log(eq("EMAIL_AD_HOC_SENT"), any(), any(), any(), any(), anyOrNull(), anyOrNull(), anyOrNull(), anyOrNull())
    }

    @Test
    fun `POST send-from-template — 400 on blank templateId (validation)`() {
        mockMvc.perform(
            post("/api/v1/admin/email-deliveries/send-from-template")
                .with(mockUser(userId = adminId, role = Role.ADMIN))
                .contentType(MediaType.APPLICATION_JSON)
                .content(reqBody(templateId = "")),
        ).andExpect(status().isBadRequest)
    }

    @Test
    fun `POST send-from-template — 400 on malformed locale string`() {
        // Pattern guards against operator typos / injection that would
        // hit Locale.forLanguageTag without a sanity check.
        mockMvc.perform(
            post("/api/v1/admin/email-deliveries/send-from-template")
                .with(mockUser(userId = adminId, role = Role.ADMIN))
                .contentType(MediaType.APPLICATION_JSON)
                .content(reqBody(locale = "this is not a locale tag!")),
        ).andExpect(status().isBadRequest)
    }

    @Test
    fun `POST send-from-template — 400 on uppercase templateId (PR-26 review-fix HIGH-1 — pattern bound)`() {
        // The PR-26 review found that templateId had no length / character
        // bound. Now constrained to MJML filename convention
        // (lower-case alphanumeric + hyphen, ≤80 chars). An uppercase
        // letter rejects at the DTO layer rather than reaching
        // SpringTemplateEngine.process.
        mockMvc.perform(
            post("/api/v1/admin/email-deliveries/send-from-template")
                .with(mockUser(userId = adminId, role = Role.ADMIN))
                .contentType(MediaType.APPLICATION_JSON)
                .content(reqBody(templateId = "Booking-Confirmed")),
        ).andExpect(status().isBadRequest)
    }

    @Test
    fun `POST send-from-template — 400 on path-traversal-shaped templateId (PR-26 review-fix HIGH-1 — pattern bound)`() {
        // Belt-and-braces: even though Thymeleaf's classpath resolver
        // (resolvablePatterns = "email/*") would fail to resolve a
        // "../" path, rejecting at the DTO layer means the operator
        // gets a 400 with a clear message instead of a 500 with a
        // Thymeleaf parse error.
        mockMvc.perform(
            post("/api/v1/admin/email-deliveries/send-from-template")
                .with(mockUser(userId = adminId, role = Role.ADMIN))
                .contentType(MediaType.APPLICATION_JSON)
                .content(reqBody(templateId = "../../etc/passwd")),
        ).andExpect(status().isBadRequest)
    }

    @Test
    fun `POST send-from-template — 409 when template is denylisted (PR-26 review-fix HIGH-1 — th-utext phishing gate)`() {
        // Templates that render an operator-controlled model variable
        // through `th:utext` (raw HTML, no escaping) are unsafe for ad-hoc
        // send — operator can inject phishing payloads. The service
        // denylist (UNSAFE_TEMPLATES_FOR_AD_HOC) blocks them with a
        // BusinessRuleException → 409. Audit MUST NOT fire (rejected
        // before send; matches the partial-failure rule).
        doThrow(BusinessRuleException("Template 'gift-card-activated' is not safe for ad-hoc send"))
            .whenever(sendService).sendFromTemplate(any(), any(), any(), anyOrNull())

        mockMvc.perform(
            post("/api/v1/admin/email-deliveries/send-from-template")
                .with(mockUser(userId = adminId, role = Role.ADMIN))
                .contentType(MediaType.APPLICATION_JSON)
                .content(reqBody(templateId = "gift-card-activated")),
        ).andExpect(status().isConflict)

        verify(auditService, never()).log(eq("EMAIL_AD_HOC_SENT"), any(), any(), any(), any(), anyOrNull(), anyOrNull(), anyOrNull(), anyOrNull())
    }

    @Test
    fun `POST send-from-template — 409 when AD_HOC feature flag is OFF (PR-26 review-fix HIGH-2 — staged-rollout gate)`() {
        // Mirror the staged-rollout matrix that gates every event-driven
        // send. Staging environments with empty `enabled-categories`
        // reject the operator tool too — without this, ad-hoc would be
        // the one path that bypasses the cutover flag and silently
        // sends real mail in pre-cutover dry-runs.
        doThrow(BusinessRuleException("Ad-hoc email send is disabled in this environment"))
            .whenever(sendService).sendFromTemplate(any(), any(), any(), anyOrNull())

        mockMvc.perform(
            post("/api/v1/admin/email-deliveries/send-from-template")
                .with(mockUser(userId = adminId, role = Role.ADMIN))
                .contentType(MediaType.APPLICATION_JSON)
                .content(reqBody()),
        ).andExpect(status().isConflict)

        verify(auditService, never()).log(eq("EMAIL_AD_HOC_SENT"), any(), any(), any(), any(), anyOrNull(), anyOrNull(), anyOrNull(), anyOrNull())
    }
}
