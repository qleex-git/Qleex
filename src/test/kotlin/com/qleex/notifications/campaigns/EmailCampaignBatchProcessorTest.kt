package com.qleex.notifications.campaigns

import com.qleex.audit.AuditService
import com.qleex.notifications.EmailSuppressionService
import com.qleex.notifications.content.EmailContent
import com.qleex.notifications.delivery.DeliveryResult
import com.qleex.notifications.delivery.EmailDeliveryService
import com.qleex.notifications.email.MarketingConsentGate
import com.qleex.notifications.enums.FailureClass
import com.qleex.notifications.repository.NotificationDeliveryRepository
import com.qleex.notifications.transport.postbox.PostboxProperties
import com.qleex.notifications.unsubscribe.UnsubscribeTokenService
import com.qleex.testUser
import com.qleex.users.entity.UserAuthIdentity
import com.qleex.users.enums.AuthProvider
import com.qleex.users.enums.Role
import com.qleex.users.repository.UserAuthIdentityRepository
import com.qleex.users.repository.UserRepository
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import jakarta.persistence.EntityManager
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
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
import java.util.concurrent.Executor

class EmailCampaignBatchProcessorTest {

    private val campaignRepository: EmailCampaignRepository = mock()
    private val sendRepository: EmailCampaignSendRepository = mock()
    private val deliveryRepository: NotificationDeliveryRepository = mock()
    private val userRepository: UserRepository = mock()
    private val userAuthIdentityRepository: UserAuthIdentityRepository = mock()
    private val consentGate: MarketingConsentGate = mock()
    private val suppressionService: EmailSuppressionService = mock()
    private val renderer: EmailCampaignRenderer = mock()
    private val emailDeliveryService: EmailDeliveryService = mock()
    private val unsubscribeTokenService: UnsubscribeTokenService = mock()
    private val postboxProperties = PostboxProperties()
    private val appUrlProperties = com.qleex.common.config.AppUrlProperties()
    private val auditService: AuditService = mock()
    private val objectMapper = JsonMapper.builder().build()
    private val meterRegistry = SimpleMeterRegistry()
    private val clock: Clock = Clock.fixed(Instant.parse("2026-05-16T12:00:00Z"), ZoneOffset.UTC)
    private val campaignsProperties = EmailCampaignsProperties()
    private val executor: Executor = Executor { it.run() }
    private val em: EntityManager = mock()

    private val dispatchService: com.qleex.notifications.dispatch.NotificationDispatchService = mock {
        // Stage 5 — default-SEND so existing tests keep passing; per-test
        // overrides (e.g. drop on PROMO_CAMPAIGNS opt-out) are explicit.
        on { shouldDispatchPolicy(any(), any(), any(), any(), org.mockito.kotlin.anyOrNull(), any()) }
            .thenReturn(com.qleex.notifications.dispatch.NotificationDispatchService.Decision.SEND)
    }

    private val processor = EmailCampaignBatchProcessor(
        campaignRepository, sendRepository, deliveryRepository, userRepository,
        userAuthIdentityRepository, consentGate, suppressionService, renderer,
        emailDeliveryService, unsubscribeTokenService, postboxProperties,
        appUrlProperties, auditService, objectMapper, meterRegistry, clock,
        campaignsProperties, dispatchService, executor, em,
    ).also { p ->
        // Self-injection (review HIGH fix): tests bypass Spring's @Lazy proxy.
        // Wiring `self = this` keeps the call site contract intact (the call
        // goes to the same instance — proxy semantics are exercised in
        // integration tests, not unit tests).
        EmailCampaignBatchProcessor::class.java.getDeclaredField("self").apply {
            isAccessible = true
            set(p, p)
        }
    }

    private val campaign = EmailCampaign(
        title = "x", subject = "y", bodyHtmlSanitized = "<p>z</p>",
        createdByEmailSnapshot = "a@q.com", createdByRoleSnapshot = "ADMIN",
        status = EmailCampaignStatus.RUNNING,
    )
    private val user = testUser(role = Role.CLIENT)
    private val send = EmailCampaignSend(campaign = campaign, user = user)

    @BeforeEach
    fun stubBasics() {
        whenever(sendRepository.findById(eq(send.id))).thenReturn(Optional.of(send))
        whenever(sendRepository.save(any<EmailCampaignSend>())).thenAnswer { it.arguments[0] as EmailCampaignSend }
        whenever(userRepository.findById(eq(user.id!!))).thenReturn(Optional.of(user))
        whenever(unsubscribeTokenService.issue(any(), any())).thenReturn("token-abc")
        whenever(renderer.render(any(), any(), any(), any())).thenReturn(stubContent())
        // Worker's native-INSERT for the delivery row goes via EntityManager;
        // stub createNativeQuery to return a no-op Query so we don't blow up
        // on the chained .setParameter/.executeUpdate calls in unit tests.
        // Real INSERT behaviour is covered by EmailCampaignLifecycleIntegrationTest.
        val noopQuery: jakarta.persistence.Query = mock()
        whenever(noopQuery.setParameter(any<Int>(), any())).thenReturn(noopQuery)
        whenever(noopQuery.executeUpdate()).thenReturn(1)
        whenever(em.createNativeQuery(any<String>())).thenReturn(noopQuery)
    }

    @Test
    fun `processSend — consent revoked routes to CONSENT_DENIED`() {
        whenever(consentGate.mayReceiveCampaign(eq(user.id!!))).thenReturn(false)

        processor.processSend(campaign, send.id)

        assertEquals(EmailCampaignSendStatus.CONSENT_DENIED, send.status)
        verify(emailDeliveryService, never()).send(any(), any())
    }

    @Test
    fun `processSend — no verified email routes to SUPPRESSED`() {
        whenever(consentGate.mayReceiveCampaign(eq(user.id!!))).thenReturn(true)
        whenever(userAuthIdentityRepository.findFirstByUserIdAndProviderAndVerifiedTrue(eq(user.id!!), eq(AuthProvider.EMAIL)))
            .thenReturn(null)

        processor.processSend(campaign, send.id)

        assertEquals(EmailCampaignSendStatus.SUPPRESSED, send.status)
        assertEquals("no_verified_email", send.lastError)
        verify(emailDeliveryService, never()).send(any(), any())
    }

    @Test
    fun `processSend — globally suppressed email routes to SUPPRESSED`() {
        whenever(consentGate.mayReceiveCampaign(eq(user.id!!))).thenReturn(true)
        whenever(userAuthIdentityRepository.findFirstByUserIdAndProviderAndVerifiedTrue(any(), any()))
            .thenReturn(identityFor("bounced@test.com"))
        whenever(suppressionService.isSuppressed(eq("bounced@test.com"))).thenReturn(true)

        processor.processSend(campaign, send.id)

        assertEquals(EmailCampaignSendStatus.SUPPRESSED, send.status)
        assertEquals("globally_suppressed", send.lastError)
        verify(emailDeliveryService, never()).send(any(), any())
    }

    @Test
    fun `Stage 5 — PROMO_CAMPAIGNS opt-out drops the send via dispatch`() {
        // Reviewer iteration-3 MEDIUM closure: FE-surfaced PROMO_CAMPAIGNS
        // toggle now affects campaigns. Consent is granted at the campaigns
        // layer; dispatch adds the category-opt-out gate on top.
        whenever(consentGate.mayReceiveCampaign(eq(user.id!!))).thenReturn(true)
        whenever(userAuthIdentityRepository.findFirstByUserIdAndProviderAndVerifiedTrue(any(), any()))
            .thenReturn(identityFor("user@test.com"))
        whenever(suppressionService.isSuppressed(any())).thenReturn(false)
        whenever(dispatchService.shouldDispatchPolicy(any(), any(), any(), any(), org.mockito.kotlin.anyOrNull(), any()))
            .thenReturn(com.qleex.notifications.dispatch.NotificationDispatchService.Decision.DROP_CATEGORY_OPT_OUT)

        processor.processSend(campaign, send.id)

        assertEquals(EmailCampaignSendStatus.SUPPRESSED, send.status)
        assertEquals("category_opt_out", send.lastError)
        verify(emailDeliveryService, never()).send(any(), any())
    }

    @Test
    fun `Stage 5 — quiet-hours window drops the send via dispatch`() {
        whenever(consentGate.mayReceiveCampaign(eq(user.id!!))).thenReturn(true)
        whenever(userAuthIdentityRepository.findFirstByUserIdAndProviderAndVerifiedTrue(any(), any()))
            .thenReturn(identityFor("user@test.com"))
        whenever(suppressionService.isSuppressed(any())).thenReturn(false)
        whenever(dispatchService.shouldDispatchPolicy(any(), any(), any(), any(), org.mockito.kotlin.anyOrNull(), any()))
            .thenReturn(com.qleex.notifications.dispatch.NotificationDispatchService.Decision.DROP_QUIET_HOURS)

        processor.processSend(campaign, send.id)

        assertEquals(EmailCampaignSendStatus.SUPPRESSED, send.status)
        assertEquals("quiet_hours", send.lastError)
        verify(emailDeliveryService, never()).send(any(), any())
    }

    @Test
    fun `processSend — provider 2xx flips to SENT and increments deliveredCount`() {
        whenever(consentGate.mayReceiveCampaign(eq(user.id!!))).thenReturn(true)
        whenever(userAuthIdentityRepository.findFirstByUserIdAndProviderAndVerifiedTrue(any(), any()))
            .thenReturn(identityFor("ok@test.com"))
        whenever(suppressionService.isSuppressed(any())).thenReturn(false)
        whenever(emailDeliveryService.send(any(), any())).thenReturn(DeliveryResult.Sent("provider-msg-123"))

        processor.processSend(campaign, send.id)

        assertEquals(EmailCampaignSendStatus.SENT, send.status)
        assertEquals(Instant.parse("2026-05-16T12:00:00Z"), send.sentAt)
        verify(campaignRepository).incrementDeliveredCount(eq(campaign.id))
    }

    @Test
    fun `processSend — TRANSIENT failure with attempts under max keeps PENDING`() {
        whenever(consentGate.mayReceiveCampaign(eq(user.id!!))).thenReturn(true)
        whenever(userAuthIdentityRepository.findFirstByUserIdAndProviderAndVerifiedTrue(any(), any()))
            .thenReturn(identityFor("flaky@test.com"))
        whenever(suppressionService.isSuppressed(any())).thenReturn(false)
        whenever(emailDeliveryService.send(any(), any())).thenReturn(
            DeliveryResult.Failed(FailureClass.TRANSIENT, "smtp 503"),
        )

        processor.processSend(campaign, send.id)

        // attempt_count was incremented from 0 → 1; maxAttempts default is 3
        assertEquals(1, send.attemptCount)
        assertEquals(EmailCampaignSendStatus.PENDING, send.status)
        assertEquals("smtp 503", send.lastError)
    }

    @Test
    fun `processSend — PERMANENT failure flips immediately to FAILED`() {
        whenever(consentGate.mayReceiveCampaign(eq(user.id!!))).thenReturn(true)
        whenever(userAuthIdentityRepository.findFirstByUserIdAndProviderAndVerifiedTrue(any(), any()))
            .thenReturn(identityFor("bad@test.com"))
        whenever(suppressionService.isSuppressed(any())).thenReturn(false)
        whenever(emailDeliveryService.send(any(), any())).thenReturn(
            DeliveryResult.Failed(FailureClass.INVALID_RECIPIENT, "invalid recipient format"),
        )

        processor.processSend(campaign, send.id)

        assertEquals(EmailCampaignSendStatus.FAILED, send.status)
        assertEquals(Instant.parse("2026-05-16T12:00:00Z"), send.failedAt)
        assertEquals(1, send.attemptCount)
    }

    @Test
    fun `processSend — TRANSIENT failure at maxAttempts flips to FAILED`() {
        val send3 = EmailCampaignSend(campaign = campaign, user = user, attemptCount = 2).also {
            whenever(sendRepository.findById(eq(it.id))).thenReturn(Optional.of(it))
            whenever(sendRepository.save(any<EmailCampaignSend>())).thenReturn(it)
        }
        whenever(consentGate.mayReceiveCampaign(eq(user.id!!))).thenReturn(true)
        whenever(userAuthIdentityRepository.findFirstByUserIdAndProviderAndVerifiedTrue(any(), any()))
            .thenReturn(identityFor("flaky@test.com"))
        whenever(suppressionService.isSuppressed(any())).thenReturn(false)
        whenever(emailDeliveryService.send(any(), any())).thenReturn(
            DeliveryResult.Failed(FailureClass.TRANSIENT, "smtp 503"),
        )

        processor.processSend(campaign, send3.id)

        assertEquals(3, send3.attemptCount)
        assertEquals(EmailCampaignSendStatus.FAILED, send3.status)
    }

    @Test
    fun `processSend — OutgoingEmail tags include campaignId + campaignSendId`() {
        whenever(consentGate.mayReceiveCampaign(eq(user.id!!))).thenReturn(true)
        whenever(userAuthIdentityRepository.findFirstByUserIdAndProviderAndVerifiedTrue(any(), any()))
            .thenReturn(identityFor("ok@test.com"))
        whenever(suppressionService.isSuppressed(any())).thenReturn(false)
        whenever(emailDeliveryService.send(any(), any())).thenReturn(DeliveryResult.Sent("msg"))

        processor.processSend(campaign, send.id)

        val cap = argumentCaptor<com.qleex.notifications.transport.OutgoingEmail>()
        verify(emailDeliveryService).send(cap.capture(), eq(EmailCampaignBatchProcessor.CAMPAIGN_EVENT_TYPE))
        val email = cap.firstValue
        assertEquals(campaign.id.toString(), email.tags["campaignId"])
        assertEquals(send.id.toString(), email.tags["campaignSendId"])
        // TRANSACTIONAL_UNTRACKED is the campaign-config-set invariant
        assertEquals(
            com.qleex.notifications.transport.ConfigurationSet.TRANSACTIONAL_UNTRACKED,
            email.configurationSet,
        )
    }

    @Test
    fun `processSend — does nothing on non-PENDING row (idempotent against re-pickup)`() {
        send.status = EmailCampaignSendStatus.SENT
        processor.processSend(campaign, send.id)
        verify(emailDeliveryService, never()).send(any(), any())
        verify(consentGate, never()).mayReceiveCampaign(any())
    }

    @Test
    fun `recordFailedAttempt — increments counter on PENDING and stays PENDING under maxAttempts`() {
        // attemptCount = 0; maxAttempts default = 3. After this call → 1, stays PENDING.
        processor.recordFailedAttempt(send.id, errorMessage = "rendering blew up")

        assertEquals(1, send.attemptCount)
        assertEquals(EmailCampaignSendStatus.PENDING, send.status)
        assertEquals("uncaught: rendering blew up", send.lastError)
    }

    @Test
    fun `recordFailedAttempt — at maxAttempts flips to FAILED (breaks the stuck-PENDING loop)`() {
        send.attemptCount = 2 // one shy of maxAttempts=3
        processor.recordFailedAttempt(send.id, errorMessage = "deliveryRepository down")

        assertEquals(3, send.attemptCount)
        assertEquals(EmailCampaignSendStatus.FAILED, send.status)
        assertEquals(Instant.parse("2026-05-16T12:00:00Z"), send.failedAt)
    }

    @Test
    fun `recordFailedAttempt — non-PENDING row is a no-op`() {
        send.status = EmailCampaignSendStatus.FAILED
        send.attemptCount = 5
        processor.recordFailedAttempt(send.id, errorMessage = "whatever")

        // No further mutation — already terminal.
        assertEquals(5, send.attemptCount)
        assertEquals(EmailCampaignSendStatus.FAILED, send.status)
    }

    private fun stubContent() = EmailContent(
        subject = "x", htmlBody = "<p>x</p>", plainBody = "x", previewText = "x",
        headers = mapOf("X-Qleex-Template" to "campaign-body", "X-Qleex-Locale" to "ru"),
    )

    private fun identityFor(email: String): UserAuthIdentity = UserAuthIdentity(
        user = user,
        provider = AuthProvider.EMAIL,
        providerUserId = email,
        verified = true,
    )
}
