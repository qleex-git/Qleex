package com.qleex.notifications.transport

import com.qleex.auth.magiclink.MagicLinkProperties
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
import org.mockito.kotlin.mock
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import java.util.Locale

/**
 * Pins the magic-link email invariants (mirrors OtpEmailServiceTest):
 *  - sensitive → TRANSACTIONAL_UNTRACKED regardless of locale (no per-user
 *    Open/Click trail on a sign-in link);
 *  - eventType MAGIC_LINK + template tag magic-link-login;
 *  - the loginUrl (credential) is passed to the renderer model;
 *  - TTL copy is derived from MagicLinkProperties (never drifts);
 *  - RU default / EN locale switch.
 */
class MagicLinkEmailServiceTest {

    private val renderer: EmailTemplateRenderer = mock()
    private val emailDeliveryService: EmailDeliveryService = mock()
    private val legal = LegalProperties(entityName = "ООО «Кликс»", supportEmail = "support@qleex.com")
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
    private val properties = MagicLinkProperties(enabled = true, ttlSeconds = 600)
    private val service = MagicLinkEmailService(renderer, emailDeliveryService, legal, postbox, properties)

    @BeforeEach
    fun setUp() {
        whenever(renderer.render(any())).thenReturn(
            EmailContent(
                subject = "Войти в Qleex",
                htmlBody = "<html>link</html>",
                plainBody = "link",
                previewText = "Нажмите кнопку, чтобы войти.",
                headers = mapOf("X-Qleex-Template" to "magic-link-login"),
            ),
        )
        whenever(emailDeliveryService.send(any(), any())).thenReturn(DeliveryResult.Sent("msg-1"))
    }

    @Test
    fun `sendMagicLink is UNTRACKED + MAGIC_LINK eventType + correct template, and passes the loginUrl`() {
        service.sendMagicLink("user@example.com", "https://qleex.com/auth/magic#token=abc")

        val sent = argumentCaptor<OutgoingEmail>()
        val eventType = argumentCaptor<String>()
        verify(emailDeliveryService).send(sent.capture(), eventType.capture())
        assertEquals(ConfigurationSet.TRANSACTIONAL_UNTRACKED, sent.firstValue.configurationSet)
        assertEquals("MAGIC_LINK", eventType.firstValue)
        assertEquals("magic-link-login", sent.firstValue.tags["template"])

        val input = argumentCaptor<EmailTemplateRenderer.RenderInput>()
        verify(renderer).render(input.capture())
        assertEquals("magic-link-login", input.firstValue.template)
        assertEquals("https://qleex.com/auth/magic#token=abc", input.firstValue.model["loginUrl"])
        assertTrue(input.firstValue.unsubscribeUrl.contains("/legal/email-types"))
    }

    @Test
    fun `ttlText is derived from configured ttlSeconds (RU default, EN on locale=en)`() {
        service.sendMagicLink("user@example.com", "https://l", locale = Locale.forLanguageTag("ru"))
        service.sendMagicLink("user@example.com", "https://l", locale = Locale.ENGLISH)

        val inputs = argumentCaptor<EmailTemplateRenderer.RenderInput>()
        verify(renderer, org.mockito.kotlin.times(2)).render(inputs.capture())
        assertEquals("Ссылка действует 10 минут.", inputs.firstValue.model["ttlText"])
        assertEquals("The link is valid for 10 minutes.", inputs.secondValue.model["ttlText"])
        assertEquals("Войти", inputs.firstValue.model["ctaLabel"])
        assertEquals("Sign in", inputs.secondValue.model["ctaLabel"])
    }
}
