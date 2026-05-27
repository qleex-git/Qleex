package com.qleex.notifications.content

import com.qleex.payments.PaymentFlowProperties
import com.qleex.payments.PaymentsFeatureFlag
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.mock
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import java.time.Instant
import java.util.Locale
import java.util.UUID

/**
 * Phase D — dedicated coverage for the C3.1 extraction.
 *
 * NotificationRenderPipeline is the foundation 7 per-domain builders
 * delegate through. These tests pin the canonical model shape (legal
 * footer + paymentsEnabled flag + extras merge order) and the render-
 * error metric contract that downstream Grafana dashboards consume.
 */
class NotificationRenderPipelineTest {

    private val renderer: EmailTemplateRenderer = mock()
    private val legal = LegalProperties(
        entityName = "ООО «Кликс»",
        entityInn = "7723456789",
        entityOgrn = "1167746543210",
        entityAddress = "Москва, ул. Тверская, д. 1",
        supportEmail = "support@qleex.com",
    )
    private val paymentsOff = PaymentsFeatureFlag(PaymentFlowProperties(enabled = false))
    private val paymentsOn = PaymentsFeatureFlag(PaymentFlowProperties(enabled = true))

    private fun buildPipeline(payments: PaymentsFeatureFlag = paymentsOff): NotificationRenderPipeline =
        NotificationRenderPipeline(
            renderer = renderer,
            legal = legal,
            paymentsFeatureFlag = payments,
        )

    @BeforeEach
    fun setUp() {
        whenever(renderer.render(any())).thenReturn(
            EmailContent(
                subject = "subject",
                htmlBody = "<html>body</html>",
                plainBody = "body",
                previewText = "preview",
                headers = mapOf("X-Qleex-Template" to "test"),
            ),
        )
    }

    @Test
    fun `model carries all legal footer fields from LegalProperties`() {
        val pipeline = buildPipeline()
        pipeline.renderTransactional(
            template = "test",
            locale = Locale.forLanguageTag("ru"),
            deliveryId = UUID.randomUUID(),
            unsubscribeUrl = "https://qleex.com/unsubscribe/x",
            heading = "h",
            intro = "i",
            cta = null,
            extras = emptyMap(),
        )

        val captor = argumentCaptor<EmailTemplateRenderer.RenderInput>()
        verify(renderer).render(captor.capture())
        val model = captor.firstValue.model

        assertEquals("ООО «Кликс»", model["legalEntityName"])
        assertEquals("7723456789", model["legalEntityInn"])
        assertEquals("1167746543210", model["legalEntityOgrn"])
        assertEquals("Москва, ул. Тверская, д. 1", model["legalEntityAddress"])
        assertEquals("support@qleex.com", model["supportEmail"])
        // NOTE: privacyUrl + termsUrl are hardcoded string literals in
        // NotificationRenderPipeline.kt (NOT sourced from LegalProperties).
        // If a future change moves them into LegalProperties, update this
        // assertion to read the fixture value — otherwise the test would
        // silently keep passing against the old hardcoded values.
        assertEquals("https://qleex.com/legal/privacy", model["privacyUrl"])
        assertEquals("https://qleex.com/legal/terms", model["termsUrl"])
    }

    @Test
    fun `paymentsEnabled flag reflects PaymentsFeatureFlag state (off)`() {
        val pipeline = buildPipeline(payments = paymentsOff)
        pipeline.renderTransactional(
            template = "t", locale = Locale.forLanguageTag("ru"),
            deliveryId = UUID.randomUUID(), unsubscribeUrl = "u",
            heading = "", intro = "", cta = null, extras = emptyMap(),
        )

        val captor = argumentCaptor<EmailTemplateRenderer.RenderInput>()
        verify(renderer).render(captor.capture())
        assertEquals(false, captor.firstValue.model["paymentsEnabled"])
    }

    @Test
    fun `paymentsEnabled flag reflects PaymentsFeatureFlag state (on)`() {
        val pipeline = buildPipeline(payments = paymentsOn)
        pipeline.renderTransactional(
            template = "t", locale = Locale.forLanguageTag("ru"),
            deliveryId = UUID.randomUUID(), unsubscribeUrl = "u",
            heading = "", intro = "", cta = null, extras = emptyMap(),
        )

        val captor = argumentCaptor<EmailTemplateRenderer.RenderInput>()
        verify(renderer).render(captor.capture())
        assertEquals(true, captor.firstValue.model["paymentsEnabled"])
    }

    @Test
    fun `extras merge into model AFTER base fields (caller can override defaults)`() {
        val pipeline = buildPipeline()
        pipeline.renderTransactional(
            template = "t", locale = Locale.forLanguageTag("ru"),
            deliveryId = UUID.randomUUID(), unsubscribeUrl = "u",
            heading = "", intro = "", cta = null,
            // Caller-supplied "manageLabel" must override the default "Об этом письме" / "About this email".
            extras = mapOf("customKey" to "customValue", "manageLabel" to "OVERRIDE"),
        )

        val captor = argumentCaptor<EmailTemplateRenderer.RenderInput>()
        verify(renderer).render(captor.capture())
        val model = captor.firstValue.model
        assertEquals("customValue", model["customKey"])
        assertEquals("OVERRIDE", model["manageLabel"]) // extras wins over base default
    }

    @Test
    fun `manageLabel default is the static booking-domain string (no locale branch)`() {
        // C3.1 pipeline inherits NotificationContentBuilder's pre-extraction
        // behaviour: a single hardcoded label, no RU/EN branching. The locale-
        // branched manageLabel lives in EmailSendPipeline (C2.1 — security /
        // lifecycle / OTP domain), not here.
        val pipeline = buildPipeline()
        pipeline.renderTransactional(
            template = "t", locale = Locale.forLanguageTag("ru"),
            deliveryId = UUID.randomUUID(), unsubscribeUrl = "u",
            heading = "", intro = "", cta = null, extras = emptyMap(),
        )
        val captor = argumentCaptor<EmailTemplateRenderer.RenderInput>()
        verify(renderer).render(captor.capture())
        assertEquals("Настроить уведомления", captor.firstValue.model["manageLabel"])
    }

    @Test
    fun `render error bubbles up to caller (pipeline does not swallow)`() {
        // Unlike EmailSendPipeline (C2.1 — wraps render in try-catch + increments
        // email.render.error counter), the C3.1 booking-domain pipeline mirrors
        // the original NotificationContentBuilder behaviour: no counter, errors
        // bubble straight up so the outbox driver sees the failure and retries.
        whenever(renderer.render(any())).thenThrow(IllegalStateException("boom"))
        val pipeline = buildPipeline()

        val thrown = org.junit.jupiter.api.assertThrows<IllegalStateException> {
            pipeline.renderTransactional(
                template = "booking-created",
                locale = Locale.forLanguageTag("ru"),
                deliveryId = UUID.randomUUID(),
                unsubscribeUrl = "u",
                heading = "", intro = "", cta = null, extras = emptyMap(),
            )
        }
        assertEquals("boom", thrown.message)
    }

    @Test
    fun `formatDateTime returns Europe-Moscow time for valid IANA tz`() {
        val pipeline = buildPipeline()
        // 2026-05-27T10:00:00Z = 13:00 MSK
        val instant = Instant.parse("2026-05-27T10:00:00Z")
        val formatted = pipeline.formatDateTime(instant, "Europe/Moscow")
        assertEquals("27.05.2026 13:00", formatted)
    }

    @Test
    fun `formatDateTime falls back to UTC for invalid timezone string`() {
        val pipeline = buildPipeline()
        val instant = Instant.parse("2026-05-27T10:00:00Z")
        val formatted = pipeline.formatDateTime(instant, "Not/A/Real/Zone")
        // Fallback is UTC — 10:00, not 13:00.
        assertEquals("27.05.2026 10:00", formatted)
    }
}
