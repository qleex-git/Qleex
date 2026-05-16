package com.qleex.notifications.campaigns

import com.qleex.audit.AuditService
import com.qleex.common.exception.BusinessRuleException
import com.qleex.common.exception.NotFoundException
import com.qleex.common.response.ErrorCode
import com.qleex.testUser
import com.qleex.users.enums.Role
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.springframework.data.domain.PageRequest
import tools.jackson.databind.json.JsonMapper
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.Optional
import java.util.UUID

class EmailCampaignServiceTest {

    private val campaignRepository: EmailCampaignRepository = mock()
    private val sanitizer = CampaignBodySanitizer(EmailCampaignsProperties())
    private val auditService: AuditService = mock()
    private val objectMapper = JsonMapper.builder().build()
    private val clock: Clock = Clock.fixed(Instant.parse("2026-05-16T12:00:00Z"), ZoneOffset.UTC)
    private val audienceQueryService: AudienceQueryService = mock()
    private val campaignsProperties = EmailCampaignsProperties()
    private val entityManager: jakarta.persistence.EntityManager = mock()

    private val service = EmailCampaignService(
        campaignRepository, sanitizer, auditService, objectMapper, clock,
        audienceQueryService, campaignsProperties, entityManager,
    )

    private val admin = testUser(id = UUID.fromString("11111111-1111-1111-1111-111111111111"), role = Role.ADMIN)

    @BeforeEach
    fun setUp() {
        whenever(campaignRepository.save(any<EmailCampaign>())).thenAnswer { it.arguments[0] as EmailCampaign }
    }

    // ── create ───────────────────────────────────────────────────────────

    @Test
    fun `create — body HTML is sanitised on write (script tag stripped before persistence)`() {
        val request = CreateEmailCampaignRequest(
            title = "Spring sale",
            subject = "30% off",
            bodyHtml = """<p>Hello</p><script>alert('xss')</script>""",
        )

        val saved = service.create(request, admin, "admin@qleex.com")

        assertTrue(saved.bodyHtmlSanitized.contains("<p>Hello</p>"))
        assertTrue(!saved.bodyHtmlSanitized.contains("<script"), "script must be stripped, got: ${saved.bodyHtmlSanitized}")
        assertTrue(!saved.bodyHtmlSanitized.contains("alert"))
    }

    @Test
    fun `create — denormalises actor email + role into snapshot columns`() {
        val request = CreateEmailCampaignRequest(
            title = "x", subject = "y", bodyHtml = "<p>z</p>",
        )

        val saved = service.create(request, admin, "admin@qleex.com")

        assertEquals("admin@qleex.com", saved.createdByEmailSnapshot)
        assertEquals("ADMIN", saved.createdByRoleSnapshot)
        assertEquals(admin.id, saved.createdByUser?.id)
    }

    @Test
    fun `create — starts in DRAFT status with all counters at zero`() {
        val saved = service.create(
            CreateEmailCampaignRequest(title = "x", subject = "y", bodyHtml = "<p>z</p>"),
            admin, "admin@qleex.com",
        )

        assertEquals(EmailCampaignStatus.DRAFT, saved.status)
        assertEquals(0, saved.audienceSize)
        assertEquals(0, saved.deliveredCount)
        assertEquals(0, saved.bounceCount)
        assertEquals(0, saved.complaintCount)
    }

    @Test
    fun `create — idempotency key dedups a second submission`() {
        val key = UUID.randomUUID()
        val existing = EmailCampaign(
            title = "old", subject = "old", bodyHtmlSanitized = "<p>old</p>",
            createdByEmailSnapshot = "admin@qleex.com", createdByRoleSnapshot = "ADMIN",
            idempotencyKey = key,
        )
        whenever(campaignRepository.findByIdempotencyKey(eq(key))).thenReturn(existing)

        val result = service.create(
            CreateEmailCampaignRequest(title = "new", subject = "new", bodyHtml = "<p>new</p>", idempotencyKey = key),
            admin, "admin@qleex.com",
        )

        assertEquals(existing.id, result.id)
        assertEquals("old", result.title) // second request did NOT overwrite
        verify(campaignRepository, never()).save(any<EmailCampaign>())
        verify(auditService, never()).log(
            action = eq("EMAIL_CAMPAIGN_CREATED"),
            actorId = anyOrNull(), entityType = anyOrNull(), entityId = anyOrNull(),
            metadata = anyOrNull(), ipAddress = anyOrNull(), userAgent = anyOrNull(),
            reason = anyOrNull(), requestId = anyOrNull(),
        )
    }

    @Test
    fun `create — audits EMAIL_CAMPAIGN_CREATED with masked-safe metadata`() {
        service.create(
            CreateEmailCampaignRequest(title = "Spring", subject = "y", bodyHtml = "<p>z</p>"),
            admin, "admin@qleex.com",
        )

        val actionCap = argumentCaptor<String>()
        verify(auditService).log(
            action = actionCap.capture(),
            actorId = anyOrNull(), entityType = anyOrNull(), entityId = anyOrNull(),
            metadata = anyOrNull(), ipAddress = anyOrNull(), userAgent = anyOrNull(),
            reason = anyOrNull(), requestId = anyOrNull(),
        )
        assertEquals("EMAIL_CAMPAIGN_CREATED", actionCap.firstValue)
    }

    @Test
    fun `create — rejects audienceFilter that is not valid JSON`() {
        val ex = assertThrows(BusinessRuleException::class.java) {
            service.create(
                CreateEmailCampaignRequest(
                    title = "x", subject = "y", bodyHtml = "<p>z</p>",
                    audienceFilter = "{this is not json",
                ),
                admin, "admin@qleex.com",
            )
        }
        assertEquals(ErrorCode.EMAIL_CAMPAIGN_INVALID_AUDIENCE_FILTER, ex.errorCode)
    }

    @Test
    fun `create — rejects audienceFilter that is JSON but not an object (array, string, null)`() {
        for (filter in listOf("[]", "\"string\"", "null", "42")) {
            val ex = assertThrows(BusinessRuleException::class.java) {
                service.create(
                    CreateEmailCampaignRequest(
                        title = "x", subject = "y", bodyHtml = "<p>z</p>",
                        audienceFilter = filter,
                    ),
                    admin, "admin@qleex.com",
                )
            }
            assertEquals(
                ErrorCode.EMAIL_CAMPAIGN_INVALID_AUDIENCE_FILTER, ex.errorCode,
                "filter=$filter should be rejected",
            )
        }
    }

    // ── update ───────────────────────────────────────────────────────────

    @Test
    fun `update — DRAFT body HTML is re-sanitised`() {
        val campaign = newDraft()
        whenever(campaignRepository.findByIdForUpdate(eq(campaign.id))).thenReturn(campaign)

        val updated = service.update(
            campaign.id,
            UpdateEmailCampaignRequest(bodyHtml = """<p>new</p><script>alert(1)</script>"""),
            admin,
        )

        assertTrue(updated.bodyHtmlSanitized.contains("<p>new</p>"))
        assertTrue(!updated.bodyHtmlSanitized.contains("<script"))
    }

    @Test
    fun `update — refuses to mutate non-DRAFT campaigns`() {
        for (status in EmailCampaignStatus.values().filter { !it.isMutableDraft }) {
            val campaign = newDraft().apply { this.status = status }
            whenever(campaignRepository.findByIdForUpdate(eq(campaign.id))).thenReturn(campaign)

            val ex = assertThrows(BusinessRuleException::class.java) {
                service.update(campaign.id, UpdateEmailCampaignRequest(title = "new"), admin)
            }
            assertEquals(
                ErrorCode.EMAIL_CAMPAIGN_NOT_MUTABLE, ex.errorCode,
                "status=$status must reject update",
            )
        }
    }

    @Test
    fun `update — partial update touches only supplied fields`() {
        val campaign = newDraft()
        whenever(campaignRepository.findByIdForUpdate(eq(campaign.id))).thenReturn(campaign)

        val originalSubject = campaign.subject
        val updated = service.update(campaign.id, UpdateEmailCampaignRequest(title = "renamed"), admin)

        assertEquals("renamed", updated.title)
        assertEquals(originalSubject, updated.subject)
    }

    @Test
    fun `update — bumps updatedAt`() {
        val campaign = newDraft().apply { updatedAt = Instant.parse("2026-05-15T00:00:00Z") }
        whenever(campaignRepository.findByIdForUpdate(eq(campaign.id))).thenReturn(campaign)

        val updated = service.update(campaign.id, UpdateEmailCampaignRequest(title = "x"), admin)

        assertNotEquals(Instant.parse("2026-05-15T00:00:00Z"), updated.updatedAt)
        assertEquals(Instant.parse("2026-05-16T12:00:00Z"), updated.updatedAt)
    }

    // ── delete ───────────────────────────────────────────────────────────

    @Test
    fun `delete — refuses to delete non-DRAFT campaigns`() {
        val campaign = newDraft().apply { status = EmailCampaignStatus.SCHEDULED }
        whenever(campaignRepository.findByIdForUpdate(eq(campaign.id))).thenReturn(campaign)

        val ex = assertThrows(BusinessRuleException::class.java) {
            service.delete(campaign.id, admin)
        }
        assertEquals(ErrorCode.EMAIL_CAMPAIGN_NOT_MUTABLE, ex.errorCode)
        verify(campaignRepository, never()).delete(any<EmailCampaign>())
    }

    @Test
    fun `delete — DRAFT campaign is deleted + audited`() {
        val campaign = newDraft()
        whenever(campaignRepository.findByIdForUpdate(eq(campaign.id))).thenReturn(campaign)

        service.delete(campaign.id, admin)

        verify(campaignRepository).delete(eq(campaign))
        val actionCap = argumentCaptor<String>()
        verify(auditService).log(
            action = actionCap.capture(),
            actorId = anyOrNull(), entityType = anyOrNull(), entityId = anyOrNull(),
            metadata = anyOrNull(), ipAddress = anyOrNull(), userAgent = anyOrNull(),
            reason = anyOrNull(), requestId = anyOrNull(),
        )
        assertEquals("EMAIL_CAMPAIGN_DELETED", actionCap.firstValue)
    }

    // ── get ──────────────────────────────────────────────────────────────

    @Test
    fun `get — missing id throws NotFoundException with EMAIL_CAMPAIGN_NOT_FOUND`() {
        whenever(campaignRepository.findById(any())).thenReturn(Optional.empty())

        val ex = assertThrows(NotFoundException::class.java) { service.get(UUID.randomUUID()) }
        assertEquals(ErrorCode.EMAIL_CAMPAIGN_NOT_FOUND, ex.errorCode)
    }

    @Test
    fun `get — returns persisted campaign`() {
        val campaign = newDraft()
        whenever(campaignRepository.findById(eq(campaign.id))).thenReturn(Optional.of(campaign))

        assertNotNull(service.get(campaign.id))
    }

    // ── lifecycle: cancel / pause / resume (B3) ──────────────────────────

    @Test
    fun `cancel — DRAFT → CANCELLED, audited`() {
        val c = newDraft()
        whenever(campaignRepository.findByIdForUpdate(eq(c.id))).thenReturn(c)
        val result = service.cancel(c.id, "ops-test", admin)
        assertEquals(EmailCampaignStatus.CANCELLED, result.status)
        verifyAuditedAction("EMAIL_CAMPAIGN_CANCELLED")
    }

    @Test
    fun `cancel — SCHEDULED → CANCELLED allowed`() {
        val c = newDraft().apply { status = EmailCampaignStatus.SCHEDULED }
        whenever(campaignRepository.findByIdForUpdate(eq(c.id))).thenReturn(c)
        assertEquals(EmailCampaignStatus.CANCELLED, service.cancel(c.id, "ops-test", admin).status)
    }

    @Test
    fun `cancel — terminal status (COMPLETED, FAILED, CANCELLED) refused`() {
        for (terminal in setOf(EmailCampaignStatus.COMPLETED, EmailCampaignStatus.FAILED, EmailCampaignStatus.CANCELLED)) {
            val c = newDraft().apply { status = terminal }
            whenever(campaignRepository.findByIdForUpdate(eq(c.id))).thenReturn(c)
            val ex = assertThrows(BusinessRuleException::class.java) { service.cancel(c.id, "ops-test", admin) }
            assertEquals(ErrorCode.EMAIL_CAMPAIGN_INVALID_STATE_TRANSITION, ex.errorCode, "terminal=$terminal must refuse cancel")
        }
    }

    @Test
    fun `pause — RUNNING → PAUSED allowed`() {
        val c = newDraft().apply { status = EmailCampaignStatus.RUNNING }
        whenever(campaignRepository.findByIdForUpdate(eq(c.id))).thenReturn(c)
        assertEquals(EmailCampaignStatus.PAUSED, service.pause(c.id, "ops-test", admin).status)
        verifyAuditedAction("EMAIL_CAMPAIGN_PAUSED")
    }

    @Test
    fun `pause — SCHEDULED → PAUSED allowed`() {
        val c = newDraft().apply { status = EmailCampaignStatus.SCHEDULED }
        whenever(campaignRepository.findByIdForUpdate(eq(c.id))).thenReturn(c)
        assertEquals(EmailCampaignStatus.PAUSED, service.pause(c.id, "ops-test", admin).status)
    }

    @Test
    fun `pause — DRAFT refused (campaign not active yet)`() {
        val c = newDraft()
        whenever(campaignRepository.findByIdForUpdate(eq(c.id))).thenReturn(c)
        val ex = assertThrows(BusinessRuleException::class.java) { service.pause(c.id, "ops-test", admin) }
        assertEquals(ErrorCode.EMAIL_CAMPAIGN_INVALID_STATE_TRANSITION, ex.errorCode)
    }

    @Test
    fun `resume — PAUSED → SCHEDULED allowed`() {
        val c = newDraft().apply { status = EmailCampaignStatus.PAUSED }
        whenever(campaignRepository.findByIdForUpdate(eq(c.id))).thenReturn(c)
        assertEquals(EmailCampaignStatus.SCHEDULED, service.resume(c.id, "ops-test", admin).status)
        verifyAuditedAction("EMAIL_CAMPAIGN_RESUMED")
    }

    @Test
    fun `resume — non-PAUSED refused`() {
        for (s in setOf(EmailCampaignStatus.DRAFT, EmailCampaignStatus.RUNNING, EmailCampaignStatus.SCHEDULED)) {
            val c = newDraft().apply { status = s }
            whenever(campaignRepository.findByIdForUpdate(eq(c.id))).thenReturn(c)
            val ex = assertThrows(BusinessRuleException::class.java) { service.resume(c.id, "ops-test", admin) }
            assertEquals(ErrorCode.EMAIL_CAMPAIGN_INVALID_STATE_TRANSITION, ex.errorCode, "status=$s must refuse resume")
        }
    }

    private fun verifyAuditedAction(expected: String) {
        val cap = argumentCaptor<String>()
        verify(auditService).log(
            action = cap.capture(),
            actorId = anyOrNull(), entityType = anyOrNull(), entityId = anyOrNull(),
            metadata = anyOrNull(), ipAddress = anyOrNull(), userAgent = anyOrNull(),
            reason = anyOrNull(), requestId = anyOrNull(),
        )
        assertEquals(expected, cap.firstValue)
    }

    // ── parseAudienceSpec (B2) ───────────────────────────────────────────

    @Test
    fun `parseAudienceSpec — empty object returns EMPTY-equivalent`() {
        val spec = service.parseAudienceSpec("{}")
        assertEquals(AudienceSpec.EMPTY, spec)
    }

    @Test
    fun `parseAudienceSpec — populated object roundtrips`() {
        val spec = service.parseAudienceSpec(
            """{"roles":["CLIENT"],"hasBookings":true,"totalBookingsMin":3}""",
        )
        assertEquals(com.qleex.users.enums.Role.CLIENT, spec.roles?.singleOrNull())
        assertEquals(true, spec.hasBookings)
        assertEquals(3, spec.totalBookingsMin)
    }

    @Test
    fun `parseAudienceSpec — malformed JSON throws EMAIL_CAMPAIGN_INVALID_AUDIENCE_FILTER`() {
        val ex = assertThrows(BusinessRuleException::class.java) {
            service.parseAudienceSpec("{not json")
        }
        assertEquals(ErrorCode.EMAIL_CAMPAIGN_INVALID_AUDIENCE_FILTER, ex.errorCode)
    }

    @Test
    fun `parseAudienceSpec — invalid Role enum value throws`() {
        val ex = assertThrows(BusinessRuleException::class.java) {
            service.parseAudienceSpec("""{"roles":["NOT_A_ROLE"]}""")
        }
        assertEquals(ErrorCode.EMAIL_CAMPAIGN_INVALID_AUDIENCE_FILTER, ex.errorCode)
    }

    @Test
    fun `parseAudienceSpec — type mismatch on totalBookingsMin throws`() {
        val ex = assertThrows(BusinessRuleException::class.java) {
            service.parseAudienceSpec("""{"totalBookingsMin":"three"}""")
        }
        assertEquals(ErrorCode.EMAIL_CAMPAIGN_INVALID_AUDIENCE_FILTER, ex.errorCode)
    }

    private fun newDraft(): EmailCampaign = EmailCampaign(
        title = "Test campaign",
        subject = "Test subject",
        bodyHtmlSanitized = "<p>body</p>",
        createdByEmailSnapshot = "admin@qleex.com",
        createdByRoleSnapshot = "ADMIN",
    )
}
