package com.qleex.masters

import com.qleex.bot.TelegramBotClient
import com.qleex.common.scheduling.ScheduledJobExecutor
import com.qleex.fixtures.MasterTestFixtures
import com.qleex.masters.repository.MasterProfileRepository
import com.qleex.notifications.contact.UserContactResolver
import com.qleex.notifications.delivery.DeliveryResult
import com.qleex.notifications.delivery.EmailDeliveryService
import com.qleex.testUser
import com.qleex.users.enums.Role
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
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
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset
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
    private val masterBot: TelegramBotClient = mock()
    private val executor: ScheduledJobExecutor = mock()

    private fun scheduler() = FeePromotionExpiryScheduler(
        masterRepository, contactResolver, emailDelivery, masterBot, executor, clock,
    )

    private fun activeMaster(endsAt: Instant, chatId: Long? = 12345L) =
        MasterTestFixtures.masterProfile(
            user = testUser(id = userId, role = Role.MASTER, telegramMasterChatId = chatId),
            id = masterId,
        ).apply {
            feePromotionEndsAt = endsAt
        }

    @Test
    fun `sendReminders dispatches email and telegram and sets idempotency flag`() {
        val master = activeMaster(endsAt = now.plus(Duration.ofDays(7)))
        whenever(masterRepository.findPromoEndingInWindow(any(), any())).thenReturn(listOf(master))
        whenever(contactResolver.resolveVerifiedContacts(eq(userId)))
            .thenReturn(UserContactResolver.ContactInfo(email = "m@example.com", phone = null))
        whenever(masterBot.isConfigured).thenReturn(true)
        whenever(emailDelivery.send(any(), any(), any(), any(), any())).thenReturn(DeliveryResult.Sent())

        val notified = scheduler().sendReminders()

        assertEquals(1, notified)
        verify(masterBot).sendMessage(eq(12345L), any())
        verify(emailDelivery).send(eq("m@example.com"), any(), any(), any(), eq("fee_promotion_t7"))
        val saved = argumentCaptor<com.qleex.masters.entity.MasterProfile>()
        verify(masterRepository).save(saved.capture())
        assertNotNull(saved.firstValue.feePromotionT7SentAt)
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
        whenever(contactResolver.resolveVerifiedContacts(eq(userId)))
            .thenReturn(UserContactResolver.ContactInfo(email = "m@example.com", phone = null))
        whenever(emailDelivery.send(any(), any(), any(), any(), any())).thenReturn(DeliveryResult.Sent())

        scheduler().sendReminders()

        verify(emailDelivery).send(eq("m@example.com"), any(), any(), any(), any())
        verifyNoInteractions(masterBot)
    }

    @Test
    fun `master without email or telegram still flips idempotency flag (no retry storm)`() {
        val master = activeMaster(endsAt = now.plus(Duration.ofDays(6).plusHours(8)), chatId = null)
        whenever(masterRepository.findPromoEndingInWindow(any(), any())).thenReturn(listOf(master))
        whenever(contactResolver.resolveVerifiedContacts(eq(userId)))
            .thenReturn(UserContactResolver.ContactInfo(email = null, phone = null))

        val notified = scheduler().sendReminders()

        assertEquals(1, notified)
        val saved = argumentCaptor<com.qleex.masters.entity.MasterProfile>()
        verify(masterRepository).save(saved.capture())
        assertEquals(now, saved.firstValue.feePromotionT7SentAt)
    }
}
