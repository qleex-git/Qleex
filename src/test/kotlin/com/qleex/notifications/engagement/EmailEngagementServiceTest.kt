package com.qleex.notifications.engagement

import com.qleex.consent.ConsentService
import com.qleex.consent.enums.AnalyticsConsentMode
import com.qleex.notifications.entity.NotificationDelivery
import com.qleex.notifications.enums.NotificationChannel
import com.qleex.notifications.repository.NotificationDeliveryRepository
import com.qleex.users.entity.User
import com.qleex.users.enums.Language
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import java.time.Instant
import java.util.UUID

/**
 * Pins the second of the two privacy gates (invariant 1 of the email plan): the engagement
 * webhook handler MUST drop Open / Click / Delivery rows for users whose ANALYTICS consent is
 * anything other than `FULL` at webhook time. The first gate is the Postbox configuration set
 * at send time; this test covers the defence-in-depth gate that catches consent revocation
 * between send and webhook.
 */
class EmailEngagementServiceTest {

    private val deliveryRepository: NotificationDeliveryRepository = mock()
    private val engagementRepository: EmailEngagementRepository = mock()
    private val consentService: ConsentService = mock()

    private lateinit var service: EmailEngagementService
    private lateinit var user: User
    private lateinit var delivery: NotificationDelivery

    private val userId = UUID.fromString("aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee")
    private val deliveryId = UUID.fromString("11111111-2222-3333-4444-555555555555")
    private val providerMessageId = "<msg-1@qleex.com>"
    private val occurredAt: Instant = Instant.parse("2026-05-09T12:00:00Z")

    @BeforeEach
    fun setUp() {
        service = EmailEngagementService(deliveryRepository, engagementRepository, consentService)
        user = userMock(userId)
        delivery = NotificationDelivery(
            outboxEventId = UUID.randomUUID(),
            user = user,
            channel = NotificationChannel.EMAIL,
            eventType = "booking-confirmed",
            recipient = "client@example.com",
            providerMessageId = providerMessageId,
            id = deliveryId,
        )
        whenever(deliveryRepository.findFirstByProviderMessageId(providerMessageId)).thenReturn(delivery)
    }

    @Test
    fun `FULL consent — engagement row persisted with privacy fields scoped`() {
        whenever(consentService.getEffectiveAnalyticsMode(userId, null)).thenReturn(AnalyticsConsentMode.FULL)

        service.recordIfConsented(
            providerMessageId = providerMessageId,
            action = EngagementAction.OPEN,
            occurredAt = occurredAt,
            // 200 chars — service must truncate to 120.
            userAgentShort = "u".repeat(200),
            // lowercase 3-letter — service must uppercase + truncate to 2.
            countryCode = "rus",
        )

        val captor = argumentCaptor<EmailEngagement>()
        verify(engagementRepository).save(captor.capture())
        val saved = captor.firstValue
        assertEquals(deliveryId, saved.deliveryId)
        assertEquals(providerMessageId, saved.providerMessageId)
        assertEquals(userId, saved.userId)
        assertEquals(EngagementAction.OPEN, saved.action)
        assertEquals(occurredAt, saved.occurredAt)
        assertEquals("booking-confirmed", saved.template)
        assertEquals(120, saved.userAgentShort?.length, "userAgent must be truncated to 120 chars")
        assertEquals("RU", saved.countryCode, "country must be uppercased + truncated to 2 chars")
    }

    @Test
    fun `REDUCED consent — engagement row dropped, no save called`() {
        whenever(consentService.getEffectiveAnalyticsMode(userId, null)).thenReturn(AnalyticsConsentMode.REDUCED)

        service.recordIfConsented(
            providerMessageId = providerMessageId,
            action = EngagementAction.OPEN,
            occurredAt = occurredAt,
            userAgentShort = "ua",
            countryCode = "RU",
        )

        verify(engagementRepository, never()).save(any())
    }

    @Test
    fun `OFF consent — engagement row dropped, no save called`() {
        whenever(consentService.getEffectiveAnalyticsMode(userId, null)).thenReturn(AnalyticsConsentMode.OFF)

        service.recordIfConsented(
            providerMessageId = providerMessageId,
            action = EngagementAction.CLICK,
            occurredAt = occurredAt,
            userAgentShort = "ua",
            countryCode = "RU",
        )

        verify(engagementRepository, never()).save(any())
    }

    @Test
    fun `unknown providerMessageId — silently dropped, no consent lookup`() {
        whenever(deliveryRepository.findFirstByProviderMessageId("<unknown@qleex.com>")).thenReturn(null)

        service.recordIfConsented(
            providerMessageId = "<unknown@qleex.com>",
            action = EngagementAction.DELIVERY,
            occurredAt = occurredAt,
            userAgentShort = null,
            countryCode = null,
        )

        verify(engagementRepository, never()).save(any())
        // Defensive: should never have asked consent service for an unmatched message.
        verify(consentService, never()).getEffectiveAnalyticsMode(any(), any())
    }

    @Test
    fun `null user-agent and country are persisted as null when consent is FULL`() {
        whenever(consentService.getEffectiveAnalyticsMode(userId, null)).thenReturn(AnalyticsConsentMode.FULL)

        service.recordIfConsented(
            providerMessageId = providerMessageId,
            action = EngagementAction.DELIVERY,
            occurredAt = occurredAt,
            userAgentShort = null,
            countryCode = null,
        )

        val captor = argumentCaptor<EmailEngagement>()
        verify(engagementRepository).save(captor.capture())
        val saved = captor.firstValue
        assertEquals(null, saved.userAgentShort)
        assertEquals(null, saved.countryCode)
    }

    private fun userMock(id: UUID): User {
        // User has many required constructor params; mock the full object then return our id.
        val u: User = mock()
        whenever(u.id).thenReturn(id)
        whenever(u.preferredLanguage).thenReturn(Language.RU)
        return u
    }
}
