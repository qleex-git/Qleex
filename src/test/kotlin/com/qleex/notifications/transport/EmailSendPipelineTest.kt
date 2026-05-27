package com.qleex.notifications.transport

import com.qleex.notifications.content.EmailContent
import com.qleex.notifications.content.EmailTemplateRenderer
import com.qleex.notifications.content.LegalProperties
import com.qleex.notifications.delivery.DeliveryResult
import com.qleex.notifications.delivery.EmailDeliveryService
import com.qleex.notifications.transport.postbox.PostboxProperties
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.mockito.kotlin.any
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.mock
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import java.util.Locale
import java.util.UUID

/**
 * Phase D — dedicated coverage for the C2.1 extraction.
 *
 * EmailSendPipeline owns the render-and-dispatch plumbing 7 lifecycle /
 * security email handlers funnel through. These tests pin the
 * non-negotiable contracts from `~/.claude/rules/common/email-templating.md`:
 *  - **Invariant 1** (TRANSACTIONAL_UNTRACKED config-set for the security
 *    family) — Open/Click tracking on password-changed / OTP-style emails
 *    would log a sensitive trail regardless of ANALYTICS consent.
 *  - **Invariant 3** (8 compliance headers): the renderer must populate
 *    them; the pipeline forwards them to OutgoingEmail.headers; the
 *    OutgoingEmail.requireCompleteHeaders() re-assertion guards SES.
 *  - Render-error metric contract (`email.render.error{template,reason,
 *    engine,locale}`) — cardinality-bounded `reason = e.javaClass.simpleName`,
 *    NOT `e.message`. Counter exists so Grafana surfaces broken templates
 *    BEFORE users report missing emails.
 *
 * Distinct from NotificationRenderPipeline (booking domain — different
 * defaults, no render-error counter). See NotificationRenderPipelineTest
 * KDoc note on the two-pipeline distinction.
 */
class EmailSendPipelineTest {

    private val renderer: EmailTemplateRenderer = mock()
    private val emailDeliveryService: EmailDeliveryService = mock()
    private val legal = LegalProperties(
        entityName = "ООО «Кликс»",
        entityInn = "7723456789",
        entityOgrn = "1167746543210",
        entityAddress = "Москва, Тверская 1",
        supportEmail = "support@qleex.com",
    )
    private val postbox = PostboxProperties(
        endpoint = "https://postbox.cloud.yandex.net",
        region = "ru-central1",
        accessKey = "ak",
        secretKey = "sk",
        webhookSecret = "wh",
        defaultFromAddress = "noreply@qleex.com",
        defaultFromName = "Qleex",
        replyToAddress = "support@qleex.com",
    )
    private val meterRegistry = SimpleMeterRegistry()

    private val pipeline = EmailSendPipeline(
        renderer = renderer,
        emailDeliveryService = emailDeliveryService,
        legal = legal,
        postboxProperties = postbox,
        meterRegistry = meterRegistry,
    )

    private val fullHeaders = mapOf(
        "List-Unsubscribe" to "<https://qleex.com/unsubscribe/x>",
        "List-Unsubscribe-Post" to "List-Unsubscribe=One-Click",
        "Auto-Submitted" to "auto-replied",
        "X-Auto-Response-Suppress" to "All",
        "Precedence" to "bulk",
        "Message-ID" to "<deadbeef@qleex.com>",
        "X-Qleex-Template" to "password-changed",
        "X-Qleex-Locale" to "ru",
    )

    @BeforeEach
    fun setUp() {
        whenever(renderer.render(any())).thenReturn(
            EmailContent(
                subject = "subject",
                htmlBody = "<html>body</html>",
                plainBody = "body",
                previewText = "preview",
                headers = fullHeaders,
            ),
        )
        whenever(emailDeliveryService.send(any(), any())).thenReturn(DeliveryResult.Sent("msg-id"))
    }

    @Test
    fun `OutgoingEmail carries all 8 compliance headers (Invariant 3)`() {
        pipeline.send(
            template = "password-changed",
            to = "u@example.com",
            locale = Locale.forLanguageTag("ru"),
            eventType = "PASSWORD_CHANGED",
            extras = emptyMap(),
        )

        val out = argumentCaptor<OutgoingEmail>()
        verify(emailDeliveryService).send(out.capture(), any())
        val headers = out.firstValue.headers

        EmailTemplateRenderer.REQUIRED_HEADERS.forEach { required ->
            assertTrue(
                headers.containsKey(required),
                "missing required header '$required' — Invariant 3 of email-templating.md",
            )
        }
    }

    @Test
    fun `config-set is TRANSACTIONAL_UNTRACKED for every send (Invariant 1)`() {
        // EmailSendPipeline hardcodes UNTRACKED — there is no consent-aware
        // branch here because the security/lifecycle family must NEVER emit
        // Open/Click. The consent-aware branch lives only in the booking
        // path (EmailDeliveryService.send).
        pipeline.send(
            template = "account-locked",
            to = "u@example.com",
            locale = Locale.forLanguageTag("ru"),
            eventType = "ACCOUNT_LOCKED",
            extras = emptyMap(),
        )

        val out = argumentCaptor<OutgoingEmail>()
        verify(emailDeliveryService).send(out.capture(), any())
        assertEquals(ConfigurationSet.TRANSACTIONAL_UNTRACKED, out.firstValue.configurationSet)
    }

    @Test
    fun `eventType is propagated to OutgoingEmail tags + EmailDeliveryService send param`() {
        pipeline.send(
            template = "new-device-login",
            to = "u@example.com",
            locale = Locale.forLanguageTag("ru"),
            eventType = "NEW_DEVICE_LOGIN",
            extras = emptyMap(),
        )

        val out = argumentCaptor<OutgoingEmail>()
        val eventType = argumentCaptor<String>()
        verify(emailDeliveryService).send(out.capture(), eventType.capture())
        assertEquals("NEW_DEVICE_LOGIN", eventType.firstValue)
        assertEquals("NEW_DEVICE_LOGIN", out.firstValue.tags["eventType"])
        assertEquals("new-device-login", out.firstValue.tags["template"])
    }

    @Test
    fun `from + replyTo + to wired from PostboxProperties + caller`() {
        pipeline.send(
            template = "x", to = "recipient@example.com",
            locale = Locale.forLanguageTag("ru"),
            eventType = "X", extras = emptyMap(),
        )

        val out = argumentCaptor<OutgoingEmail>()
        verify(emailDeliveryService).send(out.capture(), any())
        val email = out.firstValue
        assertEquals("recipient@example.com", email.to)
        assertEquals("Qleex <noreply@qleex.com>", email.from)
        assertEquals("support@qleex.com", email.replyTo)
    }

    @Test
    fun `render error increments email_render_error counter with cardinality-bounded tags`() {
        whenever(renderer.render(any())).thenThrow(IllegalStateException("boom"))

        assertThrows<IllegalStateException> {
            pipeline.send(
                template = "password-changed",
                to = "u@example.com",
                locale = Locale.forLanguageTag("ru"),
                eventType = "PASSWORD_CHANGED",
                extras = emptyMap(),
            )
        }

        // PR-32 metric contract: reason MUST be class simpleName (not e.message)
        // — Prometheus cardinality guard. ADR 0012 extension added engine + locale.
        val counter = meterRegistry.find("email.render.error")
            .tag("template", "password-changed")
            .tag("reason", "IllegalStateException")
            .tag("locale", "ru")
            .counter()
        assertNotNull(counter, "expected email.render.error counter with bounded tag set")
        assertEquals(1.0, counter!!.count())
    }

    @Test
    fun `templateFor returns admin variant for ADMIN audience and base for null`() {
        val base = pipeline.templateFor("password-changed", audience = null)
        val admin = pipeline.templateFor("password-changed", com.qleex.auth.StaffAudience.ADMIN)
        val support = pipeline.templateFor("password-changed", com.qleex.auth.StaffAudience.SUPPORT)
        assertEquals("password-changed", base)
        assertEquals("password-changed-admin", admin)
        assertEquals("password-changed-support", support)
    }

    @Test
    fun `formatDateTime emits Moscow time with MSK suffix for ru locale`() {
        val instant = java.time.Instant.parse("2026-05-27T10:00:00Z") // 13:00 MSK
        val ru = pipeline.formatDateTime(instant, Locale.forLanguageTag("ru"))
        // Format mirrors the production contract — RU uses dd.MM.yyyy HH:mm 'МСК'.
        assertTrue(ru.contains("МСК"), "expected МСК suffix for ru locale, got: $ru")
        assertTrue(ru.contains("27.05.2026"), "expected dd.MM.yyyy format, got: $ru")
    }

    @Test
    fun `formatDateTime emits Moscow time with MSK suffix for en locale (operator TZ)`() {
        val instant = java.time.Instant.parse("2026-05-27T10:00:00Z")
        val en = pipeline.formatDateTime(instant, Locale.forLanguageTag("en"))
        assertTrue(en.contains("MSK"), "expected MSK suffix for en locale, got: $en")
        assertTrue(en.contains("2026-05-27"), "expected yyyy-MM-dd format, got: $en")
    }
}
