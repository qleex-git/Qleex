package com.qleex.analytics.alerting

import com.qleex.bot.TelegramBotClient
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.junit.jupiter.MockitoSettings
import org.mockito.kotlin.*
import org.mockito.quality.Strictness
import java.util.UUID

@ExtendWith(MockitoExtension::class)
@MockitoSettings(strictness = Strictness.LENIENT)
class AlertNotificationSenderTest {

    @Mock
    lateinit var clientBot: TelegramBotClient

    @Mock
    lateinit var repository: AlertIncidentRepository

    private lateinit var sender: AlertNotificationSender

    private fun props(
        adminChatIds: List<Long> = listOf(111L, 222L),
        maxNotificationRetries: Int = 3,
    ) = AlertingProperties(
        enabled = true,
        adminChatIds = adminChatIds,
        graceEvaluations = 2,
        maxNotificationRetries = maxNotificationRetries,
        policyVersion = 1,
    )

    private fun incident(
        notificationAttempts: Int = 0,
    ): AlertIncident {
        val inc = AlertIncident(
            indicatorName = "test",
            severity = "warning",
            currentValue = 10,
            threshold = 5,
            policyVersion = 1,
            graceRemaining = 2,
        )
        val idField = AlertIncident::class.java.getDeclaredField("id")
        idField.isAccessible = true
        idField.set(inc, UUID.randomUUID())
        inc.notificationAttempts = notificationAttempts
        return inc
    }

    @BeforeEach
    fun setUp() {
        whenever(repository.save(any<AlertIncident>())).thenAnswer { it.arguments[0] }
    }

    @Test
    fun `sends notification on NEW transition`() {
        whenever(clientBot.sendMessage(any(), any())).thenReturn(true)
        sender = AlertNotificationSender(clientBot, props(), repository)
        val inc = incident()

        sender.send(AlertTransition.NEW, inc)

        verify(clientBot, times(2)).sendMessage(any(), any())
        assertNotNull(inc.notificationSentAt)
    }

    @Test
    fun `sends recovery on RESOLVED transition`() {
        whenever(clientBot.sendMessage(any(), any())).thenReturn(true)
        sender = AlertNotificationSender(clientBot, props(), repository)
        val inc = incident()

        sender.send(AlertTransition.RESOLVED, inc)

        verify(clientBot, times(2)).sendMessage(any(), any())
        assertNotNull(inc.recoverySentAt)
        assertNotNull(inc.notificationSentAt)
    }

    @Test
    fun `does not send when adminChatIds is empty`() {
        sender = AlertNotificationSender(clientBot, props(adminChatIds = emptyList()), repository)
        val inc = incident()

        sender.send(AlertTransition.NEW, inc)

        verify(clientBot, never()).sendMessage(any(), any())
    }

    @Test
    fun `increments attempts on all-chat failure`() {
        // The real client never throws — it reports failure by returning false.
        whenever(clientBot.sendMessage(any(), any())).thenReturn(false)
        sender = AlertNotificationSender(clientBot, props(), repository)
        val inc = incident()

        sender.send(AlertTransition.NEW, inc)

        assertEquals(1, inc.notificationAttempts)
        assertNull(inc.notificationSentAt)
    }

    @Test
    fun `sets notificationSentAt on any-chat success`() {
        // First chat fails, second succeeds
        whenever(clientBot.sendMessage(eq(111L), any())).thenReturn(false)
        whenever(clientBot.sendMessage(eq(222L), any())).thenReturn(true)
        sender = AlertNotificationSender(clientBot, props(), repository)
        val inc = incident()

        sender.send(AlertTransition.NEW, inc)

        assertNotNull(inc.notificationSentAt)
    }

    @Test
    fun `stops sending after max retries exhausted`() {
        sender = AlertNotificationSender(clientBot, props(maxNotificationRetries = 3), repository)
        val inc = incident(notificationAttempts = 3)

        sender.send(AlertTransition.NEW, inc)

        verify(clientBot, never()).sendMessage(any(), any())
        verify(repository, never()).save(any<AlertIncident>())
    }
}
