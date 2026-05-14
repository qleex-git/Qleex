package com.qleex.notifications.delivery

import com.qleex.notifications.EmailSuppressionService
import com.qleex.notifications.transport.ConfigurationSet
import com.qleex.notifications.transport.EmailProvider
import com.qleex.notifications.transport.EmailShadowSendProperties
import com.qleex.notifications.transport.EmailTemplateKillSwitch
import com.qleex.notifications.transport.OutgoingEmail
import com.qleex.notifications.transport.EmailSendResult
import com.qleex.notifications.transport.SendStatus
import com.qleex.notifications.transport.postbox.PostboxProperties
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import java.util.UUID

/**
 * PR-13 — focused contract for the kill-switch + shadow-send gates added
 * to [EmailDeliveryService.send]. Existing send paths are exercised
 * end-to-end via the snapshot/integration tests; this file pins the new
 * behaviour explicitly.
 *
 *  - kill-switch: flagged-off template short-circuits as PERMANENT failure
 *    BEFORE the suppression check, with `notification.email.template_killed`
 *    counter for visibility. Default-true means absent config = enabled.
 *  - shadow-send: when opted-in, fires a mirrored copy to the sink mailbox
 *    AFTER the real send. Fail-safe — a mirror error never affects the
 *    production result. New deliveryId so Postbox doesn't dedup; X-Qleex-Shadow
 *    marker header on the mirror only.
 */
class EmailDeliveryServiceTest {

    private val emailProvider: EmailProvider = mock()
    private val suppressionService: EmailSuppressionService = mock()
    private val meterRegistry = SimpleMeterRegistry()
    private val postboxProperties = PostboxProperties()

    private fun build(
        killSwitch: EmailTemplateKillSwitch? = null,
        shadow: EmailShadowSendProperties? = null,
    ) = EmailDeliveryService(
        emailProvider = emailProvider,
        postboxProperties = postboxProperties,
        suppressionService = suppressionService,
        meterRegistry = meterRegistry,
        templateKillSwitch = killSwitch,
        shadowSendProperties = shadow,
    )

    private fun email(
        to: String = "alice@example.com",
        template: String = "booking-confirmed",
    ) = OutgoingEmail(
        deliveryId = UUID.randomUUID(),
        to = to,
        from = "noreply@qleex.com",
        replyTo = "support@qleex.com",
        subject = "Test",
        htmlBody = "<p>Hi</p>",
        plainBody = "Hi",
        headers = mapOf(
            "List-Unsubscribe" to "<mailto:unsub@qleex.com>",
            "List-Unsubscribe-Post" to "List-Unsubscribe=One-Click",
            "Auto-Submitted" to "auto-generated",
            "X-Auto-Response-Suppress" to "All",
            "Precedence" to "bulk",
            "Message-ID" to "<test@qleex.com>",
            "X-Qleex-Template" to template,
            "X-Qleex-Locale" to "ru",
        ),
        tags = mapOf("template" to template),
        configurationSet = ConfigurationSet.TRANSACTIONAL_UNTRACKED,
    )

    @BeforeEach
    fun setUp() {
        whenever(suppressionService.isSuppressed(any())).thenReturn(false)
        whenever(emailProvider.send(any())).thenReturn(
            EmailSendResult(status = SendStatus.SENT, providerMessageId = "msg-1", errorMessage = null, errorCode = null),
        )
    }

    // ── kill-switch ────────────────────────────────────────────────────────

    @Test
    fun `kill-switch off — template flagged false short-circuits as PERMANENT, suppression and provider never called`() {
        val killSwitch = EmailTemplateKillSwitch().apply {
            enabled = mapOf("booking-confirmed" to false)
        }
        val service = build(killSwitch = killSwitch)

        val result = service.send(email(template = "booking-confirmed"), eventType = "BOOKING_CONFIRMED")

        assertTrue(result is DeliveryResult.Failed && result.failureClass == com.qleex.notifications.enums.FailureClass.PERMANENT)
        verify(emailProvider, never()).send(any())
        verify(suppressionService, never()).isSuppressed(any())
        assertEquals(
            1.0,
            meterRegistry.counter("notification.email.template_killed", "template", "booking-confirmed", "eventType", "BOOKING_CONFIRMED").count(),
        )
    }

    @Test
    fun `kill-switch absent — default true, send proceeds`() {
        val killSwitch = EmailTemplateKillSwitch() // empty map → default-true for everything
        val service = build(killSwitch = killSwitch)

        val result = service.send(email(template = "booking-confirmed"), eventType = "BOOKING_CONFIRMED")

        assertTrue(result is DeliveryResult.Sent)
        verify(emailProvider).send(any())
    }

    @Test
    fun `kill-switch null (test-construction) — gate is no-op, send proceeds`() {
        // Pre-PR-13 callers pass no kill-switch dep; the gate must default
        // to "always pass" so the behaviour is unchanged.
        val service = build(killSwitch = null)

        val result = service.send(email(), eventType = "BOOKING_CONFIRMED")

        assertTrue(result is DeliveryResult.Sent)
    }

    // ── shadow-send ────────────────────────────────────────────────────────

    @Test
    fun `shadow off (master switch false) — no mirror fires`() {
        val shadow = EmailShadowSendProperties().apply {
            enabled = false
            sinkRecipient = "shadow@qleex.com"
            templates = mapOf("booking-confirmed" to true)
        }
        val service = build(shadow = shadow)

        service.send(email(template = "booking-confirmed"), eventType = "BOOKING_CONFIRMED")

        // Real send only — no mirror.
        verify(emailProvider, times(1)).send(any())
    }

    @Test
    fun `shadow on but template not opted-in — no mirror fires`() {
        val shadow = EmailShadowSendProperties().apply {
            enabled = true
            sinkRecipient = "shadow@qleex.com"
            templates = mapOf("waitlist-slot-available" to true) // different template opted in
        }
        val service = build(shadow = shadow)

        service.send(email(template = "booking-confirmed"), eventType = "BOOKING_CONFIRMED")

        verify(emailProvider, times(1)).send(any())
    }

    @Test
    fun `shadow on + template opted-in — mirror fires with sink recipient and X-Qleex-Shadow header`() {
        val shadow = EmailShadowSendProperties().apply {
            enabled = true
            sinkRecipient = "shadow@qleex.com"
            templates = mapOf("booking-confirmed" to true)
        }
        val service = build(shadow = shadow)

        service.send(email(template = "booking-confirmed"), eventType = "BOOKING_CONFIRMED")

        // 2 sends: real to alice@example.com + mirror to shadow@qleex.com.
        val cap = argumentCaptor<OutgoingEmail>()
        verify(emailProvider, times(2)).send(cap.capture())
        val real = cap.firstValue
        val shadowCopy = cap.secondValue
        assertEquals("alice@example.com", real.to)
        assertEquals("shadow@qleex.com", shadowCopy.to)
        assertEquals("1", shadowCopy.headers["X-Qleex-Shadow"])
        // Mirror gets a fresh deliveryId so Postbox dedup doesn't reject it
        // as a duplicate of the original.
        assertTrue(real.deliveryId != shadowCopy.deliveryId, "mirror must use a fresh deliveryId")
        assertEquals(
            1.0,
            meterRegistry.counter("notification.email.shadow_send", "template", "booking-confirmed", "result", "sent").count(),
        )
    }

    @Test
    fun `shadow on but sink recipient blank — no mirror fires (defence-in-depth)`() {
        val shadow = EmailShadowSendProperties().apply {
            enabled = true
            sinkRecipient = "" // misconfig
            templates = mapOf("booking-confirmed" to true)
        }
        val service = build(shadow = shadow)

        service.send(email(template = "booking-confirmed"), eventType = "BOOKING_CONFIRMED")

        verify(emailProvider, times(1)).send(any())
    }

    @Test
    fun `shadow mirror failure — production result unaffected, error counter increments`() {
        val shadow = EmailShadowSendProperties().apply {
            enabled = true
            sinkRecipient = "shadow@qleex.com"
            templates = mapOf("booking-confirmed" to true)
        }
        val service = build(shadow = shadow)
        // First call (real) succeeds; second call (mirror) throws.
        whenever(emailProvider.send(any()))
            .thenReturn(EmailSendResult(SendStatus.SENT, "msg-1", null, null))
            .thenThrow(RuntimeException("Postbox blip"))

        val result = service.send(email(template = "booking-confirmed"), eventType = "BOOKING_CONFIRMED")

        // CRITICAL: the production caller's result is the REAL send's result.
        // A failed shadow mirror must not cascade.
        assertTrue(result is DeliveryResult.Sent)
        assertEquals(
            1.0,
            meterRegistry.counter("notification.email.shadow_send", "template", "booking-confirmed", "result", "error").count(),
        )
    }

    @Test
    fun `kill-switched template — shadow does not fire either (short-circuit BEFORE provider)`() {
        // The template kill-switch returns BEFORE the provider call; shadow
        // mirror fires only after the provider call; so a kill-switched
        // template cannot leak via shadow either. Pin this so a future
        // refactor that moves the shadow above the kill-switch surfaces.
        val killSwitch = EmailTemplateKillSwitch().apply {
            enabled = mapOf("booking-confirmed" to false)
        }
        val shadow = EmailShadowSendProperties().apply {
            enabled = true
            sinkRecipient = "shadow@qleex.com"
            templates = mapOf("booking-confirmed" to true)
        }
        val service = build(killSwitch = killSwitch, shadow = shadow)

        service.send(email(template = "booking-confirmed"), eventType = "BOOKING_CONFIRMED")

        verify(emailProvider, never()).send(any())
    }
}
