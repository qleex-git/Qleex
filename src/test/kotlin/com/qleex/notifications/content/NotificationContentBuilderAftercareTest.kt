package com.qleex.notifications.content

import com.qleex.common.outbox.AftercareEventData
import com.qleex.payments.PaymentFlowProperties
import com.qleex.payments.PaymentsFeatureFlag
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.springframework.context.support.ResourceBundleMessageSource
import org.thymeleaf.spring6.SpringTemplateEngine
import org.thymeleaf.templatemode.TemplateMode
import org.thymeleaf.templateresolver.ClassLoaderTemplateResolver
import java.util.Locale
import java.util.UUID

/**
 * PR-9 — pins the XSS-escape contract on aftercare email rendering.
 * The master writes free-form `aftercareContent`; the template uses Thymeleaf
 * raw-render `[(${instructionsHtml})]` so paragraph breaks survive. Without
 * server-side escape a master pasting `<script>alert(1)</script>` would
 * deliver an executable payload to every client they've served.
 *
 * Lighter-weight than @SpringBootTest — instantiates the renderer with the
 * same setup the snapshot tests use.
 */
class NotificationContentBuilderAftercareTest {

    private val builder = NotificationContentBuilder(
        renderer = buildRenderer(),
        legal = LegalProperties(),
        paymentsFeatureFlag = PaymentsFeatureFlag(PaymentFlowProperties(enabled = false)),
    )

    private val baseData = AftercareEventData(
        bookingId = UUID.fromString("11111111-1111-1111-1111-111111111111"),
        bookingNumber = "BN-001",
        clientId = UUID.fromString("22222222-2222-2222-2222-222222222222"),
        clientChatId = null,
        clientName = "Иван",
        masterName = "Анна",
        masterTimezone = "Europe/Moscow",
        aftercareContent = "Wash gently",
        serviceName = "Окрашивание",
    )

    @Test
    fun `buildAftercareEmail — script tag in master content is escaped, never appears as-is in HTML`() {
        val malicious = baseData.copy(aftercareContent = "<script>alert('xss')</script>")

        val email = builder.buildAftercareEmail(
            data = malicious,
            locale = Locale.forLanguageTag("ru"),
            deliveryId = UUID.randomUUID(),
            unsubscribeUrl = "https://qleex.com/email/unsubscribe?token=stub",
        )

        // Critical XSS contract: literal `<script>` opening tag must NOT survive escape.
        // If this fails, master-authored content is rendered raw and a malicious master
        // can run JS in every recipient's mail client.
        assertFalse(email.htmlBody.contains("<script>"), "Raw <script> tag leaked into HTML body")
        assertFalse(email.htmlBody.contains("</script>"), "Raw </script> tag leaked into HTML body")

        // Escaped form SHOULD appear (proves we're rendering the content at all — a
        // regression that drops the field would also pass the negative assertions).
        assertTrue(
            email.htmlBody.contains("&lt;script&gt;"),
            "Escaped content not present — aftercareContent may not be reaching the template at all",
        )
    }

    @Test
    fun `buildAftercareEmail — img onerror vector is escaped (not just script-tag)`() {
        // The script-tag test catches the most-cited XSS payload, but the realistic
        // inputs are unquoted attribute injections that don't need any literal
        // `<script>` characters. Pin the broader contract here so a regression to a
        // weaker escaper (e.g. one that only handles angle-brackets) fails loudly.
        // Use a recognisable marker in the payload so we can pin assertions
        // against the master-content slot specifically — the email shell has
        // legitimate <img> tags (e.g. brand banner) that would false-positive
        // a bare `<img` substring search.
        val attrXss = baseData.copy(aftercareContent = "<img src=qleex-pr9-xss-marker onerror=alert(1)>")

        val email = builder.buildAftercareEmail(
            data = attrXss,
            locale = Locale.forLanguageTag("ru"),
            deliveryId = UUID.randomUUID(),
            unsubscribeUrl = "https://qleex.com/email/unsubscribe?token=stub",
        )

        // Critical: the unescaped payload (with the marker) must NOT appear as a
        // live tag. If it did, the recipient's mail client would fetch the
        // attacker-controlled URL on render (firing onerror).
        assertFalse(
            email.htmlBody.contains("<img src=qleex-pr9-xss-marker"),
            "Raw <img> attack payload survived escape — XSS sink open",
        )
        // Positive complement: the escaped form IS present (proves master content
        // is reaching the template, not just being silently dropped).
        assertTrue(
            email.htmlBody.contains("&lt;img src=qleex-pr9-xss-marker"),
            "Escaped form not present — master content may not be reaching the template",
        )
    }

    @Test
    fun `buildAftercareEmail — single-quote in master content is escaped (event-handler attr vector)`() {
        // HtmlUtils.htmlEscape maps `'` → `&#39;`. Pinning this protects against the
        // `<a href='...' onclick='steal()'>` vector if the template ever wraps content
        // in single-quoted attributes.
        val singleQuote = baseData.copy(aftercareContent = "'; onclick='alert(1)")

        val email = builder.buildAftercareEmail(
            data = singleQuote,
            locale = Locale.forLanguageTag("ru"),
            deliveryId = UUID.randomUUID(),
            unsubscribeUrl = "https://qleex.com/email/unsubscribe?token=stub",
        )

        assertTrue(
            email.htmlBody.contains("&#39;") || email.htmlBody.contains("&apos;"),
            "Single-quote was not HTML-encoded — Spring's HtmlUtils contract changed",
        )
    }

    @Test
    fun `buildAftercareEmail — newlines are converted to br so paragraph breaks survive`() {
        val multiline = baseData.copy(
            aftercareContent = "First 48h:\n- No washing\n- No heat",
        )

        val email = builder.buildAftercareEmail(
            data = multiline,
            locale = Locale.forLanguageTag("ru"),
            deliveryId = UUID.randomUUID(),
            unsubscribeUrl = "https://qleex.com/email/unsubscribe?token=stub",
        )

        // Pin the user-visible UX: master writes plain text with newlines, recipient
        // sees paragraph breaks. A regression that drops the newline-to-<br> step
        // would render everything on one line.
        assertTrue(email.htmlBody.contains("<br>"), "Newlines were not converted to <br>")
    }

    /** Mirrors EmailHtmlSnapshotTest.buildRenderer — keeps test setup consistent. */
    private fun buildRenderer(): EmailTemplateRenderer {
        val htmlResolver = ClassLoaderTemplateResolver().apply {
            prefix = "templates/"; suffix = ".html"; templateMode = TemplateMode.HTML
            characterEncoding = "UTF-8"; isCacheable = false; order = 1
            resolvablePatterns = setOf("email/*")
        }
        val textResolver = ClassLoaderTemplateResolver().apply {
            prefix = "templates/"; suffix = ""; templateMode = TemplateMode.TEXT
            characterEncoding = "UTF-8"; isCacheable = false; order = 2
            resolvablePatterns = setOf("email/*.txt")
        }
        val messageSource = ResourceBundleMessageSource().apply {
            setBasenames("messages/email/email", "messages/email/legal")
            setDefaultEncoding("UTF-8"); setUseCodeAsDefaultMessage(false)
            setFallbackToSystemLocale(false)
        }
        val engine = SpringTemplateEngine().apply {
            addTemplateResolver(htmlResolver); addTemplateResolver(textResolver)
            setTemplateEngineMessageSource(messageSource)
        }
        return EmailTemplateRenderer(engine, messageSource)
    }
}
