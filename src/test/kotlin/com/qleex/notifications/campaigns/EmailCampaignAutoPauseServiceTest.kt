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
        // Default window check returns zeros — individual tests override
        // when exercising the sliding-window path.
        whenever(sendRepository.countWindowEvents(any(), any())).thenReturn(WindowEventCounts(0, 0, 0))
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

    @Test
    fun `window check — fires when lifetime ratio is clean but recent surge is over threshold`() {
        // Lifetime: 10 000 sent, 50 bounces → 0.5 % — way under 2 %.
        // Window: in the last 5 min, 90 sent + 10 bounce → ratio 10/100 = 10 %.
        // Lifetime check would silently allow this surge.
        campaign.deliveredCount = 10_000
        campaign.bounceCount = 50
        whenever(sendRepository.countWindowEvents(eq(campaign.id), any()))
            .thenReturn(WindowEventCounts(sent = 90, bounce = 10, complaint = 0))

        service.onBounce(makeDelivery(campaignId = campaign.id, campaignSendId = send.id))

        assertEquals(EmailCampaignStatus.PAUSED, campaign.status)
    }

    @Test
    fun `window check — does NOT fire when window total under minSends gate`() {
        // Window has 50 events total — under 100 min. No pause regardless of ratio.
        // Lifetime also under min-sends → both checks decline.
        campaign.deliveredCount = 50
        campaign.bounceCount = 25 // 50 % lifetime ratio but under min-sends
        whenever(sendRepository.countWindowEvents(eq(campaign.id), any()))
            .thenReturn(WindowEventCounts(sent = 25, bounce = 25, complaint = 0))

        service.onBounce(makeDelivery(campaignId = campaign.id, campaignSendId = send.id))

        assertEquals(EmailCampaignStatus.RUNNING, campaign.status)
    }

    @Test
    fun `window check — disabled when pauseThresholdWindowMinutes is 0 → lifetime-only`() {
        val disabledProps = EmailCampaignsProperties(pauseThresholdWindowMinutes = 0)
        val disabledService = EmailCampaignAutoPauseService(
            campaignRepository, sendRepository, auditService, objectMapper,
            meterRegistry, clock, disabledProps,
        )
        // Lifetime clean, window dirty. With window disabled → no pause.
        campaign.deliveredCount = 10_000
        campaign.bounceCount = 50 // 0.5 % lifetime
        whenever(sendRepository.countWindowEvents(eq(campaign.id), any()))
            .thenReturn(WindowEventCounts(sent = 90, bounce = 10, complaint = 0))

        disabledService.onBounce(makeDelivery(campaignId = campaign.id, campaignSendId = send.id))

        assertEquals(EmailCampaignStatus.RUNNING, campaign.status)
    }

    @Test
    fun `window check — complaint surge in window pauses below SLA-strict 0_1pct`() {
        // Window: 10 000 sent + 12 complaints → 12/10012 = 0.12 % > 0.1 %.
        // Lifetime kept clean to prove window-only firing.
        campaign.deliveredCount = 100_000
        campaign.complaintCount = 10 // 0.01 % lifetime — well under 0.1 %
        whenever(sendRepository.countWindowEvents(eq(campaign.id), any()))
            .thenReturn(WindowEventCounts(sent = 10_000, bounce = 0, complaint = 12))

        service.onComplaint(makeDelivery(campaignId = campaign.id, campaignSendId = send.id))

        assertEquals(EmailCampaignStatus.PAUSED, campaign.status)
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
