package com.qleex.masters

import com.qleex.bot.TelegramBotClient
import com.qleex.common.scheduling.ScheduledJobExecutor
import com.qleex.consent.ConsentService
import com.qleex.consent.enums.AnalyticsConsentMode
import com.qleex.fixtures.MasterTestFixtures
import com.qleex.masters.repository.MasterProfileRepository
import com.qleex.notifications.contact.UserContactResolver
import com.qleex.notifications.delivery.DeliveryResult
import com.qleex.notifications.delivery.EmailDeliveryService
import com.qleex.notifications.transport.ConfigurationSet
import com.qleex.notifications.transport.OutgoingEmail
import com.qleex.notifications.transport.postbox.PostboxProperties
import com.qleex.testUser
import com.qleex.users.enums.Role
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.junit.jupiter.MockitoSettings
import org.mockito.kotlin.any
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.verify
import org.mockito.kotlin.verifyNoInteractions
import org.mockito.kotlin.whenever
import org.mockito.quality.Strictness
import org.springframework.transaction.support.TransactionCallback
import org.springframework.transaction.support.TransactionTemplate
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset
import java.util.Optional
import java.util.UUID

@ExtendWith(MockitoExtension::class)
@MockitoSettings(strictness = Strictness.LENIENT)
class FeePromotionExpirySchedulerTest {

    private val masterId = UUID.fromString("00000000-0000-0000-0000-000000000010")
    private val userId = UUID.fromString("00000000-0000-0000-0000-000000000001")
    private val now = Instant.parse("2026-05-06T09:00:00Z")
    private val clock = Clock.fixed(now, ZoneOffset.UTC)

    private val masterRepository: MasterProfileRepository = mock()
    private val contactResolver: UserContactResolver = mock()
    private val emailDelivery: EmailDeliveryService = mock()

    // Audit-2026-05-09 Phase 3 (B4): scheduler now calls ConsentService to pick
    // ConfigurationSet.TRACKED vs UNTRACKED before each email; previously
    // delegated to the deprecated 5-arg send() which hard-coded UNTRACKED.
    private val consentService: ConsentService = mock()
    private val postboxProperties = PostboxProperties(
        endpoint = "https://postbox.cloud.yandex.net",
        accessKey = "test-key",
        secretKey = "test-secret",
        region = "ru-central1",
        defaultFromAddress = "noreply@qleex.com",
        defaultFromName = "Qleex",
        replyToAddress = "support@qleex.com",
        webhookSecret = "webhook-secret-not-used-in-this-test",
    )

    private val masterBot: TelegramBotClient = mock()
    private val executor: ScheduledJobExecutor = mock()

    // Inline transaction template — runs the callback synchronously without
    // touching a real persistence context. Mirrors how other scheduler tests
    // in the codebase substitute the executor.
    private val transactionTemplate: TransactionTemplate = mock<TransactionTemplate>().apply {
        whenever(execute(any<TransactionCallback<Any?>>())).thenAnswer { invocation ->
            @Suppress("UNCHECKED_CAST")
            val cb = invocation.arguments[0] as TransactionCallback<Any?>
            cb.doInTransaction(mock())
        }
    }

    private fun scheduler() = FeePromotionExpiryScheduler(
        masterRepository, contactResolver, emailDelivery, consentService, postboxProperties,
        masterBot, executor, transactionTemplate, clock,
    )

    private fun activeMaster(endsAt: Instant, chatId: Long? = 12345L, displayName: String = "Test Master") =
        MasterTestFixtures.masterProfile(
            user = testUser(id = userId, role = Role.MASTER, telegramMasterChatId = chatId),
            id = masterId,
            displayName = displayName,
        ).apply {
            feePromotionEndsAt = endsAt
        }

    @Test
    fun `sendReminders dispatches email and telegram and sets idempotency flag`() {
        val master = activeMaster(endsAt = now.plus(Duration.ofDays(7)))
        whenever(masterRepository.findPromoEndingInWindow(any(), any())).thenReturn(listOf(master))
        whenever(masterRepository.findById(eq(masterId))).thenReturn(Optional.of(master))
        whenever(contactResolver.resolveVerifiedContacts(eq(userId)))
            .thenReturn(UserContactResolver.ContactInfo(email = "m@example.com", phone = null))
        whenever(masterBot.isConfigured).thenReturn(true)
        whenever(consentService.getEffectiveAnalyticsMode(eq(userId), eq(null)))
            .thenReturn(AnalyticsConsentMode.OFF)
        whenever(emailDelivery.send(any<OutgoingEmail>(), any())).thenReturn(DeliveryResult.Sent())

        val notified = scheduler().sendReminders()

        assertEquals(1, notified)
        verify(masterBot).sendMessage(eq(12345L), any())
        val outgoing = argumentCaptor<OutgoingEmail>()
        verify(emailDelivery).send(outgoing.capture(), eq("fee_promotion_t7"))
        assertEquals("m@example.com", outgoing.firstValue.to)
        val saved = argumentCaptor<com.qleex.masters.entity.MasterProfile>()
        verify(masterRepository).save(saved.capture())
        assertNotNull(saved.firstValue.feePromotionT7SentAt)
    }

    @Test
    fun `consent FULL routes to TRANSACTIONAL_TRACKED configuration set`() {
        val master = activeMaster(endsAt = now.plus(Duration.ofDays(7)))
        whenever(masterRepository.findPromoEndingInWindow(any(), any())).thenReturn(listOf(master))
        whenever(masterRepository.findById(eq(masterId))).thenReturn(Optional.of(master))
        whenever(contactResolver.resolveVerifiedContacts(eq(userId)))
            .thenReturn(UserContactResolver.ContactInfo(email = "m@example.com", phone = null))
        whenever(consentService.getEffectiveAnalyticsMode(eq(userId), eq(null)))
            .thenReturn(AnalyticsConsentMode.FULL)
        whenever(emailDelivery.send(any<OutgoingEmail>(), any())).thenReturn(DeliveryResult.Sent())

        scheduler().sendReminders()

        val outgoing = argumentCaptor<OutgoingEmail>()
        verify(emailDelivery).send(outgoing.capture(), eq("fee_promotion_t7"))
        assertEquals(ConfigurationSet.TRANSACTIONAL_TRACKED, outgoing.firstValue.configurationSet)
    }

    @Test
    fun `consent OFF routes to TRANSACTIONAL_UNTRACKED configuration set`() {
        val master = activeMaster(endsAt = now.plus(Duration.ofDays(7)))
        whenever(masterRepository.findPromoEndingInWindow(any(), any())).thenReturn(listOf(master))
        whenever(masterRepository.findById(eq(masterId))).thenReturn(Optional.of(master))
        whenever(contactResolver.resolveVerifiedContacts(eq(userId)))
            .thenReturn(UserContactResolver.ContactInfo(email = "m@example.com", phone = null))
        whenever(consentService.getEffectiveAnalyticsMode(eq(userId), eq(null)))
            .thenReturn(AnalyticsConsentMode.OFF)
        whenever(emailDelivery.send(any<OutgoingEmail>(), any())).thenReturn(DeliveryResult.Sent())

        scheduler().sendReminders()

        val outgoing = argumentCaptor<OutgoingEmail>()
        verify(emailDelivery).send(outgoing.capture(), eq("fee_promotion_t7"))
        assertEquals(ConfigurationSet.TRANSACTIONAL_UNTRACKED, outgoing.firstValue.configurationSet)
    }

    @Test
    fun `consent REDUCED routes to TRANSACTIONAL_UNTRACKED configuration set`() {
        val master = activeMaster(endsAt = now.plus(Duration.ofDays(7)))
        whenever(masterRepository.findPromoEndingInWindow(any(), any())).thenReturn(listOf(master))
        whenever(masterRepository.findById(eq(masterId))).thenReturn(Optional.of(master))
        whenever(contactResolver.resolveVerifiedContacts(eq(userId)))
            .thenReturn(UserContactResolver.ContactInfo(email = "m@example.com", phone = null))
        whenever(consentService.getEffectiveAnalyticsMode(eq(userId), eq(null)))
            .thenReturn(AnalyticsConsentMode.REDUCED)
        whenever(emailDelivery.send(any<OutgoingEmail>(), any())).thenReturn(DeliveryResult.Sent())

        scheduler().sendReminders()

        val outgoing = argumentCaptor<OutgoingEmail>()
        verify(emailDelivery).send(outgoing.capture(), eq("fee_promotion_t7"))
        assertEquals(ConfigurationSet.TRANSACTIONAL_UNTRACKED, outgoing.firstValue.configurationSet)
    }

    @Test
    fun `outgoing email carries the eight required compliance headers`() {
        val master = activeMaster(endsAt = now.plus(Duration.ofDays(7)))
        whenever(masterRepository.findPromoEndingInWindow(any(), any())).thenReturn(listOf(master))
        whenever(masterRepository.findById(eq(masterId))).thenReturn(Optional.of(master))
        whenever(contactResolver.resolveVerifiedContacts(eq(userId)))
            .thenReturn(UserContactResolver.ContactInfo(email = "m@example.com", phone = null))
        whenever(consentService.getEffectiveAnalyticsMode(eq(userId), eq(null)))
            .thenReturn(AnalyticsConsentMode.OFF)
        whenever(emailDelivery.send(any<OutgoingEmail>(), any())).thenReturn(DeliveryResult.Sent())

        scheduler().sendReminders()

        val outgoing = argumentCaptor<OutgoingEmail>()
        verify(emailDelivery).send(outgoing.capture(), eq("fee_promotion_t7"))
        // Must not throw — runtime guard for invariant 3 of email-templating contract.
        outgoing.firstValue.requireCompleteHeaders()
        assertEquals("fee_promotion_t7", outgoing.firstValue.headers["X-Qleex-Template"])
        assertEquals("ru", outgoing.firstValue.headers["X-Qleex-Locale"])
    }

    @Test
    fun `empty window is a no-op`() {
        whenever(masterRepository.findPromoEndingInWindow(any(), any())).thenReturn(emptyList())

        val notified = scheduler().sendReminders()

        assertEquals(0, notified)
        verifyNoInteractions(emailDelivery, contactResolver, masterBot)
    }

    @Test
    fun `master without telegram chat still gets email`() {
        val master = activeMaster(endsAt = now.plus(Duration.ofDays(6).plusHours(12)), chatId = null)
        whenever(masterRepository.findPromoEndingInWindow(any(), any())).thenReturn(listOf(master))
        whenever(masterRepository.findById(eq(masterId))).thenReturn(Optional.of(master))
        whenever(contactResolver.resolveVerifiedContacts(eq(userId)))
            .thenReturn(UserContactResolver.ContactInfo(email = "m@example.com", phone = null))
        whenever(consentService.getEffectiveAnalyticsMode(eq(userId), eq(null)))
            .thenReturn(AnalyticsConsentMode.OFF)
        whenever(emailDelivery.send(any<OutgoingEmail>(), any())).thenReturn(DeliveryResult.Sent())

        scheduler().sendReminders()

        val outgoing = argumentCaptor<OutgoingEmail>()
        verify(emailDelivery).send(outgoing.capture(), eq("fee_promotion_t7"))
        assertEquals("m@example.com", outgoing.firstValue.to)
        verifyNoInteractions(masterBot)
    }

    @Test
    fun `master without email or telegram still flips idempotency flag (no retry storm)`() {
        val master = activeMaster(endsAt = now.plus(Duration.ofDays(6).plusHours(8)), chatId = null)
        whenever(masterRepository.findPromoEndingInWindow(any(), any())).thenReturn(listOf(master))
        whenever(masterRepository.findById(eq(masterId))).thenReturn(Optional.of(master))
        whenever(contactResolver.resolveVerifiedContacts(eq(userId)))
            .thenReturn(UserContactResolver.ContactInfo(email = null, phone = null))

        val notified = scheduler().sendReminders()

        assertEquals(1, notified)
        val saved = argumentCaptor<com.qleex.masters.entity.MasterProfile>()
        verify(masterRepository).save(saved.capture())
        assertEquals(now, saved.firstValue.feePromotionT7SentAt)
    }

    @Test
    fun `concurrent admin clear after fetch returns cleanly without NPE`() {
        // Race: query returned the master, but admin cleared feePromotionEndsAt
        // before processOne ran. We must not throw — just skip gracefully.
        val master = activeMaster(endsAt = now.plus(Duration.ofDays(7))).apply {
            feePromotionEndsAt = null  // simulate concurrent clear
        }
        whenever(masterRepository.findPromoEndingInWindow(any(), any())).thenReturn(listOf(master))

        val notified = scheduler().sendReminders()

        // We "notify" the loop iteration but no delivery happened. Idempotency
        // flag is NOT set because deliverOne early-returned.
        // TODO(audit-followup): rename `notified` to `processed` — counter is
        // incremented per loop iteration regardless of actual delivery, which
        // misleads monitoring metrics. Tracked in plan Phase 18 backlog.
        assertEquals(1, notified)
        verifyNoInteractions(emailDelivery, masterBot)
    }

    @Test
    fun `displayName with HTML is escaped in email body to prevent XSS`() {
        val malicious = "<script>alert(1)</script>Anna"
        val master = activeMaster(endsAt = now.plus(Duration.ofDays(7)), displayName = malicious)
        whenever(masterRepository.findPromoEndingInWindow(any(), any())).thenReturn(listOf(master))
        whenever(masterRepository.findById(eq(masterId))).thenReturn(Optional.of(master))
        whenever(contactResolver.resolveVerifiedContacts(eq(userId)))
            .thenReturn(UserContactResolver.ContactInfo(email = "m@example.com", phone = null))
        whenever(consentService.getEffectiveAnalyticsMode(eq(userId), eq(null)))
            .thenReturn(AnalyticsConsentMode.OFF)
        whenever(emailDelivery.send(any<OutgoingEmail>(), any())).thenReturn(DeliveryResult.Sent())

        scheduler().sendReminders()

        val outgoing = argumentCaptor<OutgoingEmail>()
        verify(emailDelivery).send(outgoing.capture(), eq("fee_promotion_t7"))

        val html = outgoing.firstValue.htmlBody
        // HTML body must contain the escaped form, never the raw <script>.
        assertFalse(html.contains("<script>"), "raw <script> must not leak into HTML email body")
        assertTrue(html.contains("&lt;script&gt;"), "displayName should appear escaped: $html")

        // Plain-text body intentionally keeps raw text — clients render it verbatim,
        // no markup interpretation. This documents that decision.
        assertTrue(outgoing.firstValue.plainBody.contains("<script>"))
    }
}
