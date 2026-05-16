package com.qleex.notifications.campaigns

import com.qleex.audit.AuditService
import com.qleex.notifications.entity.NotificationDelivery
import com.qleex.notifications.enums.NotificationChannel
import com.qleex.testUser
import com.qleex.users.enums.Role
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import org.junit.jupiter.api.Assertions.assertEquals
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
import tools.jackson.databind.json.JsonMapper
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.Optional
import java.util.UUID

class EmailCampaignAutoPauseServiceTest {

    private val campaignRepository: EmailCampaignRepository = mock()
    private val sendRepository: EmailCampaignSendRepository = mock()
    private val auditService: AuditService = mock()
    private val objectMapper = JsonMapper.builder().build()
    private val meterRegistry = SimpleMeterRegistry()
    private val clock: Clock = Clock.fixed(Instant.parse("2026-05-16T12:00:00Z"), ZoneOffset.UTC)
    private val campaignsProperties = EmailCampaignsProperties()
    // defaults: bouncePauseThresholdPercent=2.0, complaintPauseThresholdPercent=0.1,
    // pauseThresholdMinSends=100

    private val service = EmailCampaignAutoPauseService(
        campaignRepository, sendRepository, auditService, objectMapper,
        meterRegistry, clock, campaignsProperties,
    )

    private val user = testUser(role = Role.CLIENT)
    private val campaign = EmailCampaign(
        title = "x", subject = "y", bodyHtmlSanitized = "<p>z</p>",
        createdByEmailSnapshot = "a@q.com", createdByRoleSnapshot = "ADMIN",
        status = EmailCampaignStatus.RUNNING,
    )
    private val send = EmailCampaignSend(campaign = campaign, user = user)

    @BeforeEach
    fun stubBasics() {
        whenever(campaignRepository.findById(eq(campaign.id))).thenReturn(Optional.of(campaign))
        whenever(sendRepository.findById(eq(send.id))).thenReturn(Optional.of(send))
        whenever(sendRepository.save(any<EmailCampaignSend>())).thenAnswer { it.arguments[0] as EmailCampaignSend }
        whenever(campaignRepository.save(any<EmailCampaign>())).thenAnswer { it.arguments[0] as EmailCampaign }
    }

    @Test
    fun `onBounce — non-campaign delivery is a no-op`() {
        val delivery = makeDelivery(campaignId = null, campaignSendId = null)
        service.onBounce(delivery)
        verify(campaignRepository, never()).incrementBounceCount(any())
        verify(sendRepository, never()).findById(any())
    }

    @Test
    fun `onBounce — increments counter + marks send FAILED`() {
        send.status = EmailCampaignSendStatus.SENT
        val delivery = makeDelivery(campaignId = campaign.id, campaignSendId = send.id)
        service.onBounce(delivery)
        verify(campaignRepository).incrementBounceCount(eq(campaign.id))
        assertEquals(EmailCampaignSendStatus.FAILED, send.status)
        assertEquals("hard_bounce", send.lastError)
        assertEquals(Instant.parse("2026-05-16T12:00:00Z"), send.failedAt)
    }

    @Test
    fun `onBounce — does NOT pause below pauseThresholdMinSends`() {
        campaign.deliveredCount = 99 // below 100 min
        campaign.bounceCount = 99 // 100% bounce rate — but min-sends gate blocks pause
        val delivery = makeDelivery(campaignId = campaign.id, campaignSendId = send.id)
        service.onBounce(delivery)
        assertEquals(EmailCampaignStatus.RUNNING, campaign.status, "must NOT pause under min-sends gate")
        verify(auditService, never()).log(
            action = eq("EMAIL_CAMPAIGN_AUTO_PAUSED"),
            actorId = anyOrNull(), entityType = anyOrNull(), entityId = anyOrNull(),
            metadata = anyOrNull(), ipAddress = anyOrNull(), userAgent = anyOrNull(),
            reason = anyOrNull(), requestId = anyOrNull(),
        )
    }

    @Test
    fun `onBounce — pauses when bounce rate exceeds threshold (above min-sends)`() {
        // 5 bounces / 100 delivered = 5% — over the 2% default threshold
        campaign.deliveredCount = 100
        campaign.bounceCount = 5
        val delivery = makeDelivery(campaignId = campaign.id, campaignSendId = send.id)

        service.onBounce(delivery)

        assertEquals(EmailCampaignStatus.PAUSED, campaign.status)
        val actionCap = argumentCaptor<String>()
        verify(auditService).log(
            action = actionCap.capture(),
            actorId = anyOrNull(), entityType = anyOrNull(), entityId = anyOrNull(),
            metadata = anyOrNull(), ipAddress = anyOrNull(), userAgent = anyOrNull(),
            reason = anyOrNull(), requestId = anyOrNull(),
        )
        assertEquals("EMAIL_CAMPAIGN_AUTO_PAUSED", actionCap.firstValue)
    }

    @Test
    fun `onBounce — does NOT pause below threshold even with min-sends satisfied`() {
        // 1 bounce / 100 delivered = 1% — under 2% threshold
        campaign.deliveredCount = 100
        campaign.bounceCount = 1
        val delivery = makeDelivery(campaignId = campaign.id, campaignSendId = send.id)

        service.onBounce(delivery)

        assertEquals(EmailCampaignStatus.RUNNING, campaign.status)
    }

    @Test
    fun `onBounce — idempotent on already-PAUSED campaign`() {
        campaign.status = EmailCampaignStatus.PAUSED
        campaign.deliveredCount = 100
        campaign.bounceCount = 10
        val delivery = makeDelivery(campaignId = campaign.id, campaignSendId = send.id)

        service.onBounce(delivery)

        // Still PAUSED, no second audit fired.
        assertEquals(EmailCampaignStatus.PAUSED, campaign.status)
        verify(auditService, never()).log(
            action = eq("EMAIL_CAMPAIGN_AUTO_PAUSED"),
            actorId = anyOrNull(), entityType = anyOrNull(), entityId = anyOrNull(),
            metadata = anyOrNull(), ipAddress = anyOrNull(), userAgent = anyOrNull(),
            reason = anyOrNull(), requestId = anyOrNull(),
        )
    }

    @Test
    fun `onComplaint — strict 0_1pct threshold (Yandex SLA bias)`() {
        // 1 complaint / 1000 delivered = 0.1% — exactly AT threshold.
        // currentPct >= threshold trips the pause.
        campaign.deliveredCount = 1000
        campaign.complaintCount = 1
        val delivery = makeDelivery(campaignId = campaign.id, campaignSendId = send.id)

        service.onComplaint(delivery)

        assertEquals(EmailCampaignStatus.PAUSED, campaign.status)
    }

    @Test
    fun `onComplaint — non-campaign delivery is a no-op`() {
        val delivery = makeDelivery(campaignId = null, campaignSendId = null)
        service.onComplaint(delivery)
        verify(campaignRepository, never()).incrementComplaintCount(any())
    }

    @Test
    fun `onBounce — terminal campaign (COMPLETED) does not pause`() {
        campaign.status = EmailCampaignStatus.COMPLETED
        campaign.deliveredCount = 100
        campaign.bounceCount = 10
        val delivery = makeDelivery(campaignId = campaign.id, campaignSendId = send.id)
        service.onBounce(delivery)
        assertEquals(EmailCampaignStatus.COMPLETED, campaign.status)
    }

    private fun makeDelivery(campaignId: UUID?, campaignSendId: UUID?): NotificationDelivery {
        return NotificationDelivery(
            outboxEventId = UUID.randomUUID(),
            user = user,
            channel = NotificationChannel.EMAIL,
            eventType = "EMAIL_CAMPAIGN_SEND",
            recipient = "u@test.com",
            campaignId = campaignId,
            campaignSendId = campaignSendId,
        )
    }
}
