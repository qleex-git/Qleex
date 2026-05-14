package com.qleex.notifications.handler

import com.qleex.common.config.AppUrlProperties
import com.qleex.common.outbox.DomainEventType
import com.qleex.common.outbox.GiftCardActivatedEventData
import com.qleex.notifications.delivery.DeliveryResult
import com.qleex.notifications.enums.NotificationChannel
import com.qleex.notifications.repository.NotificationDeliveryRepository
import com.qleex.notifications.transport.EmailFeatureFlag
import com.qleex.notifications.transport.LifecycleEmailService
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
import tools.jackson.databind.ObjectMapper
import java.time.Instant
import java.util.UUID

/**
 * Behavioural contract for [GiftCardNotificationHandler] — PR-12 review-fix.
 *
 *  - feature-flag off → skip + counter, no send
 *  - dedup row exists → skip + counter, no send
 *  - blank recipientEmail → skip + counter, no send
 *  - happy path → send with mapped payload
 *  - personal message passed through to LifecycleEmailService AS-IS (escape
 *    happens inside that service, NOT here — separation pinned by test)
 */
class GiftCardNotificationHandlerTest {

    private val lifecycleEmailService: LifecycleEmailService = mock()
    private val emailFeatureFlag: EmailFeatureFlag = mock()
    private val deliveryRepository: NotificationDeliveryRepository = mock()
    private val meterRegistry = SimpleMeterRegistry()
    private val objectMapper = ObjectMapper()

    private val appUrlProperties = AppUrlProperties(
        clientBaseUrl = "https://qleex.com",
        masterBaseUrl = "https://master.qleex.com",
        adminBaseUrl = "https://admin.qleex.com",
    )

    private val handler = GiftCardNotificationHandler(
        lifecycleEmailService = lifecycleEmailService,
        appUrlProperties = appUrlProperties,
        emailFeatureFlag = emailFeatureFlag,
        deliveryRepository = deliveryRepository,
        objectMapper = objectMapper,
        meterRegistry = meterRegistry,
    )

    private val aggregateId = UUID.fromString("11111111-1111-1111-1111-111111111111")

    private fun payload(
        recipientEmail: String? = "alice@example.com",
        message: String? = null,
        masterName: String? = "Анна",
        purchaserName: String? = "Иван",
    ): String {
        val data = GiftCardActivatedEventData(
            giftCardId = UUID.fromString("22222222-2222-2222-2222-222222222222"),
            code = "QLX-TEST-001",
            amountKopecks = 500_000L,
            purchaserName = purchaserName,
            recipientName = "Алиса",
            recipientEmail = recipientEmail,
            recipientPhone = null,
            message = message,
            masterName = masterName,
            expiresAt = Instant.parse("2026-12-31T20:00:00Z"),
        )
        return objectMapper.writeValueAsString(data)
    }

    @BeforeEach
    fun setUp() {
        whenever(emailFeatureFlag.isEnabled(DomainEventType.GIFT_CARD_ACTIVATED)).thenReturn(true)
        whenever(deliveryRepository.existsByOutboxEventIdAndChannel(any(), eq(NotificationChannel.EMAIL))).thenReturn(false)
        whenever(lifecycleEmailService.sendGiftCardActivated(any(), any(), any(), any(), any(), any(), any(), any(), any()))
            .thenReturn(DeliveryResult.Sent("msg-1"))
    }

    @Test
    fun `feature-flag off — skip with counter, send never called`() {
        whenever(emailFeatureFlag.isEnabled(DomainEventType.GIFT_CARD_ACTIVATED)).thenReturn(false)

        handler.handle(DomainEventType.GIFT_CARD_ACTIVATED, payload(), aggregateId)

        verify(lifecycleEmailService, never()).sendGiftCardActivated(any(), any(), any(), any(), any(), any(), any(), any(), any())
        assertEquals(1.0, meterRegistry.counter("notification.gift_card.skipped", "reason", "feature_flag_disabled").count())
    }

    @Test
    fun `dedup row exists — skip with counter, send never called`() {
        whenever(deliveryRepository.existsByOutboxEventIdAndChannel(eq(aggregateId), eq(NotificationChannel.EMAIL)))
            .thenReturn(true)

        handler.handle(DomainEventType.GIFT_CARD_ACTIVATED, payload(), aggregateId)

        verify(lifecycleEmailService, never()).sendGiftCardActivated(any(), any(), any(), any(), any(), any(), any(), any(), any())
        assertEquals(1.0, meterRegistry.counter("notification.gift_card.skipped", "reason", "dedup").count())
    }

    @Test
    fun `blank recipient email — skip with counter, send never called`() {
        handler.handle(DomainEventType.GIFT_CARD_ACTIVATED, payload(recipientEmail = "  "), aggregateId)

        verify(lifecycleEmailService, never()).sendGiftCardActivated(any(), any(), any(), any(), any(), any(), any(), any(), any())
        assertEquals(1.0, meterRegistry.counter("notification.gift_card.skipped", "reason", "no_recipient_email").count())
    }

    @Test
    fun `happy path — send with mapped payload + sent counter`() {
        handler.handle(DomainEventType.GIFT_CARD_ACTIVATED, payload(message = "Поздравляю!"), aggregateId)

        verify(lifecycleEmailService).sendGiftCardActivated(
            to = eq("alice@example.com"),
            locale = any(),
            purchaserName = eq("Иван"),
            masterContextLine = eq("Доступно у мастера Анна"),
            amountDisplay = any(),
            code = eq("QLX-TEST-001"),
            expiresAtDisplay = eq("31.12.2026"),
            personalMessage = eq("Поздравляю!"),
            catalogUrl = eq("https://qleex.com/catalog"),
        )
        assertEquals(1.0, meterRegistry.counter("notification.gift_card.sent").count())
    }

    @Test
    fun `XSS — script-tag in buyer message is passed RAW to LifecycleEmailService (escape lives there)`() {
        // PR-12 review-fix HIGH-3 — pin the architectural contract: handler does
        // NOT escape; the LifecycleEmailService method does. Splitting the escape
        // would create two places to keep in sync; co-location is safer. The
        // sender-side escape is exercised by NotificationContentBuilderAftercare-
        // style tests at the LifecycleEmailService layer (covered by snapshots
        // + the dedicated escape test for the analogous aftercare path in PR-9).
        val malicious = "<script>alert(1)</script>"
        handler.handle(DomainEventType.GIFT_CARD_ACTIVATED, payload(message = malicious), aggregateId)

        val cap = argumentCaptor<String>()
        verify(lifecycleEmailService).sendGiftCardActivated(
            to = any(), locale = any(), purchaserName = any(), masterContextLine = any(),
            amountDisplay = any(), code = any(), expiresAtDisplay = any(),
            personalMessage = cap.capture(),
            catalogUrl = any(),
        )
        // Pin: handler forwards raw, NOT pre-escaped. Co-location of escape with
        // the template that needs it is the design choice. If a future refactor
        // moved the escape into the handler, both sites would need the same
        // logic — this test fails loudly on that drift.
        assertEquals(malicious, cap.firstValue)
    }

    @Test
    fun `master name absent — context line falls back to generic`() {
        handler.handle(DomainEventType.GIFT_CARD_ACTIVATED, payload(masterName = null), aggregateId)

        verify(lifecycleEmailService).sendGiftCardActivated(
            to = any(), locale = any(), purchaserName = anyOrNull(),
            masterContextLine = eq("Доступно у любого мастера на Qleex"),
            amountDisplay = any(), code = any(), expiresAtDisplay = any(),
            personalMessage = anyOrNull(), catalogUrl = any(),
        )
    }
}
