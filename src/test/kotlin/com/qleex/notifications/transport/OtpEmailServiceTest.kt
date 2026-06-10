package com.qleex.notifications.transport

import com.qleex.notifications.content.EmailContent
import com.qleex.notifications.content.EmailTemplateRenderer
import com.qleex.notifications.content.LegalProperties
import com.qleex.notifications.delivery.DeliveryResult
import com.qleex.notifications.delivery.EmailDeliveryService
import com.qleex.notifications.transport.postbox.PostboxProperties
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import java.util.Locale

/**
 * PR-40 audit T1/T2 follow-up — bootstrap unit test for [OtpEmailService].
 *
 * Pins the two security-critical invariants that PR-review-time eyes can't
 * easily verify by reading the class:
 *  - `configurationSet == TRANSACTIONAL_UNTRACKED` regardless of locale /
 *    staff flag — OTP recipients MUST NOT get a per-user open/click trail.
 *  - `eventType == "OTP_STAFF"` when `staff = true`, `"OTP"` otherwise —
 *    drives the suppression-list category mapping + ops dashboards.
 */
class OtpEmailServiceTest {

    private val renderer: EmailTemplateRenderer = mock()
    private val emailDeliveryService: EmailDeliveryService = mock()
    private val legal = LegalProperties(
        entityName = "ООО «Кликс»",
        entityInn = "7723456789",
        entityOgrn = "1167746543210",
        entityAddress = "Москва, ул. Тверская, д. 1",
        supportEmail = "support@qleex.com",
    )
    private val postbox = PostboxProperties(
        endpoint = "https://postbox.cloud.yandex.net",
        region = "ru-central1",
        accessKey = "access-key",
        secretKey = "secret-key",
        webhookSecret = "wh-secret",
        defaultFromAddress = "noreply@qleex.com",
        defaultFromName = "Qleex",
        replyToAddress = "support@qleex.com",
    )

    private val service = OtpEmailService(renderer, emailDeliveryService, legal, postbox)

    @BeforeEach
    fun setUp() {
        whenever(renderer.render(any())).thenReturn(
            EmailContent(
                subject = "Your sign-in code · Qleex",
                htmlBody = "<html>123456</html>",
                plainBody = "Code: 123456",
                previewText = "Your sign-in code",
                headers = mapOf("X-Qleex-Template" to "otp-login"),
            ),
        )
        whenever(emailDeliveryService.send(any(), any())).thenReturn(DeliveryResult.Sent("msg-1"))
    }

    @Test
    fun `sendCode hardcodes TRANSACTIONAL_UNTRACKED regardless of consent — OTP must never track`() {
        // The whole point of OTP emails being UNTRACKED is that open
        // events on these would log a per-user sign-in trail visible
        // in the Postbox dashboard — sensitive even when the user has
        // GRANTED analytics consent for non-OTP categories. Hardcoded
        // here, not consent-driven.
        service.sendCode("user@example.com", "123456")

        val sent = argumentCaptor<OutgoingEmail>()
        verify(emailDeliveryService).send(sent.capture(), any())
        assertEquals(ConfigurationSet.TRANSACTIONAL_UNTRACKED, sent.firstValue.configurationSet)
    }

    @Test
    fun `sendCode uses OTP eventType for non-staff sends`() {
        service.sendCode("user@example.com", "123456", staff = false)

        val eventTypeCap = argumentCaptor<String>()
        verify(emailDeliveryService).send(any(), eventTypeCap.capture())
        assertEquals("OTP", eventTypeCap.firstValue)
    }

    @Test
    fun `sendCode uses OTP_STAFF eventType + subject suffix for staff sends`() {
        service.sendCode("admin@example.com", "654321", staff = true)

        val sent = argumentCaptor<OutgoingEmail>()
        val eventTypeCap = argumentCaptor<String>()
        verify(emailDeliveryService).send(sent.capture(), eventTypeCap.capture())
        assertEquals("OTP_STAFF", eventTypeCap.firstValue)
        // Subject suffix keeps the operator inbox filter from mixing with user OTPs.
        assertTrue(
            sent.firstValue.subject.endsWith("(staff)"),
            "staff subject must end with (staff), got: ${sent.firstValue.subject}",
        )
        assertEquals("true", sent.firstValue.tags["staff"])
    }

    @Test
    fun `sendCode passes the code into the renderer model`() {
        service.sendCode("user@example.com", "987654")

        val input = argumentCaptor<EmailTemplateRenderer.RenderInput>()
        verify(renderer).render(input.capture())
        assertEquals("otp-login", input.firstValue.template)
        assertEquals("987654", input.firstValue.model["code"])
    }

    @Test
    fun `sendCode picks Russian ttlText by default, English when locale=en`() {
        service.sendCode("user@example.com", "123456")
        service.sendCode("user@example.com", "123456", locale = Locale.ENGLISH)

        val inputs = argumentCaptor<EmailTemplateRenderer.RenderInput>()
        verify(renderer, org.mockito.kotlin.times(2)).render(inputs.capture())
        assertEquals("Код действует 5 минут.", inputs.firstValue.model["ttlText"])
        assertEquals("The code is valid for 5 minutes.", inputs.secondValue.model["ttlText"])
    }

    @Test
    fun `staff sendCode falls back to base otp-login when the branded template fails to render`() {
        // Regression guard for the 2026-06-08 master-OTP incident class: a
        // brand-variant template whose i18n keys / registration shipped in a
        // LATER image throws at render → without the fallback the whole OTP
        // request 500s and the operator can never sign in. The fallback must
        // degrade to base `otp-login` (always present) so sign-in still works.
        whenever(renderer.render(any())).thenAnswer { inv ->
            val input = inv.getArgument<EmailTemplateRenderer.RenderInput>(0)
            if (input.template == "otp-login-admin") {
                throw org.springframework.context.NoSuchMessageException("otp-login-admin.subject")
            }
            EmailContent(
                subject = "Код для входа · Qleex",
                htmlBody = "<html>654321</html>",
                plainBody = "Code: 654321",
                previewText = "Your sign-in code",
                headers = mapOf("X-Qleex-Template" to "otp-login"),
            )
        }

        // staff=true, audience defaults to ADMIN → otp-login-admin (throws) → fallback.
        val result = service.sendCode("admin@example.com", "654321", staff = true)

        assertTrue(result is DeliveryResult.Sent, "fallback must still deliver, got: $result")
        val inputs = argumentCaptor<EmailTemplateRenderer.RenderInput>()
        verify(renderer, org.mockito.kotlin.times(2)).render(inputs.capture())
        assertEquals("otp-login-admin", inputs.firstValue.template)
        assertEquals("otp-login", inputs.secondValue.template, "second render must be the base fallback")
        // The OTP itself is unchanged across the fallback.
        assertEquals("654321", inputs.secondValue.model["code"])
        // Still a staff send end-to-end (subject suffix + eventType preserved).
        val sent = argumentCaptor<OutgoingEmail>()
        val eventTypeCap = argumentCaptor<String>()
        verify(emailDeliveryService).send(sent.capture(), eventTypeCap.capture())
        assertEquals("OTP_STAFF", eventTypeCap.firstValue)
        assertTrue(sent.firstValue.subject.endsWith("(staff)"))
    }

    @Test
    fun `sendCode does NOT swallow a base otp-login render failure`() {
        // The fallback only applies to brand variants. If the base template
        // itself fails there's nothing safe to degrade to, so the error must
        // propagate (caller surfaces it / alerting fires) rather than silently
        // pretend an OTP was sent.
        whenever(renderer.render(any()))
            .thenThrow(org.springframework.context.NoSuchMessageException("otp-login.subject"))

        org.junit.jupiter.api.assertThrows<org.springframework.context.NoSuchMessageException> {
            service.sendCode("user@example.com", "123456")
        }
    }

    @Test
    fun `sendCode emits X-Qleex-Template tag and unsubscribe URL placeholder`() {
        service.sendCode("user@example.com", "123456")

        val sent = argumentCaptor<OutgoingEmail>()
        verify(emailDeliveryService).send(sent.capture(), eq("OTP"))
        assertEquals("otp-login", sent.firstValue.tags["template"])
        // Unsubscribe URL is non-functional for OTP but must be present
        // (renderer requires it for the List-Unsubscribe compliance header).
        val input = argumentCaptor<EmailTemplateRenderer.RenderInput>()
        verify(renderer).render(input.capture())
        assertTrue(
            input.firstValue.unsubscribeUrl.contains("/legal/email-types"),
            "unsubscribeUrl must point at the email-types static page, got: ${input.firstValue.unsubscribeUrl}",
        )
    }
}
