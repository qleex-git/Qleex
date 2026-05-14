package com.qleex.notifications.content

import com.qleex.common.outbox.AbandonedBookingRecoveryEventData
import com.qleex.payments.PaymentFlowProperties
import com.qleex.payments.PaymentsFeatureFlag
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.springframework.context.support.ResourceBundleMessageSource
import org.thymeleaf.spring6.SpringTemplateEngine
import org.thymeleaf.templatemode.TemplateMode
import org.thymeleaf.templateresolver.ClassLoaderTemplateResolver
import java.time.Instant
import java.util.Locale
import java.util.UUID

/**
 * PR-16 — pins the abandoned-booking-recovery email contract. The TG
 * counterpart `NotificationService.notifyAbandonedBookingRecovery` is the
 * baseline; the email leg adds another channel for the same event.
 *
 * Critical invariants:
 *  - desiredStartDisplay rendered in the master's timezone (not UTC, not
 *    server-local — a Vladivostok master sees their slot in Vladivostok
 *    hours, but the client recipient also sees it in Vladivostok hours
 *    because that's the master's slot timezone)
 *  - Unknown timezone → Europe/Moscow fallback + WARN log
 *  - serviceName / masterName flow through the template's `[[${...}]]`
 *    text-escape (no raw render in this template) so they're safe for
 *    operator-controlled values
 */
class NotificationContentBuilderAbandonedBookingTest {

    private val builder = NotificationContentBuilder(
        renderer = buildRenderer(),
        legal = LegalProperties(),
        paymentsFeatureFlag = PaymentsFeatureFlag(PaymentFlowProperties(enabled = false)),
    )

    private val baseData = AbandonedBookingRecoveryEventData(
        clientId = UUID.fromString("11111111-1111-1111-1111-111111111111"),
        clientChatId = null,
        masterName = "Анна Тестова",
        masterSlug = "anna-testova",
        serviceName = "Маникюр + покрытие",
        desiredStart = Instant.parse("2026-05-30T11:00:00Z"),
        masterTimezone = "Europe/Moscow",
        intentId = UUID.fromString("22222222-2222-2222-2222-222222222222"),
        masterId = UUID.fromString("33333333-3333-3333-3333-333333333333"),
        serviceId = UUID.fromString("44444444-4444-4444-4444-444444444444"),
    )

    @Test
    fun `RU — heading, master name, service name, time in Moscow timezone all render`() {
        val email = builder.buildAbandonedBookingRecoveryEmail(
            data = baseData,
            locale = Locale.forLanguageTag("ru"),
            deliveryId = UUID.randomUUID(),
            unsubscribeUrl = "https://qleex.com/u",
            ctaUrl = "https://qleex.com/masters/anna-testova?date=2026-05-30&service=...&source=recovery",
        )
        assertTrue(email.htmlBody.contains("Слот ещё свободен"))
        assertTrue(email.htmlBody.contains("Анна Тестова"))
        assertTrue(email.htmlBody.contains("Маникюр + покрытие"))
        // 11:00 UTC + Moscow (+3) = 14:00 local on 30.05.2026
        assertTrue(email.htmlBody.contains("30.05.2026 14:00"), "Expected Moscow-local time formatting")
        assertTrue(email.htmlBody.contains("Завершить запись"))
    }

    @Test
    fun `EN — heading, intro and CTA switch to English`() {
        val email = builder.buildAbandonedBookingRecoveryEmail(
            data = baseData,
            locale = Locale.ENGLISH,
            deliveryId = UUID.randomUUID(),
            unsubscribeUrl = "https://qleex.com/u",
            ctaUrl = "https://qleex.com/masters/anna-testova?date=2026-05-30&service=...&source=recovery",
        )
        assertTrue(email.htmlBody.contains("Your slot is still open"))
        assertTrue(email.htmlBody.contains("You started booking"))
        assertTrue(email.htmlBody.contains("Finish booking"))
    }

    @Test
    fun `Vladivostok timezone — slot rendered in master's local hours, not Moscow`() {
        // Critical timezone-correctness pin. A Vladivostok master booking a
        // 10:00 local slot exposes the same slot to the client. If the email
        // displayed 10:00 in Moscow time, the client would arrive 7 hours
        // late.
        val data = baseData.copy(
            masterTimezone = "Asia/Vladivostok",
            // 01:00 UTC = 11:00 Vladivostok (+10).
            desiredStart = Instant.parse("2026-05-30T01:00:00Z"),
        )
        val email = builder.buildAbandonedBookingRecoveryEmail(
            data = data,
            locale = Locale.forLanguageTag("ru"),
            deliveryId = UUID.randomUUID(),
            unsubscribeUrl = "https://qleex.com/u",
            ctaUrl = "https://qleex.com/x",
        )
        assertTrue(email.htmlBody.contains("30.05.2026 11:00"), "Expected Vladivostok-local time, not UTC or Moscow")
    }

    @Test
    fun `unknown master timezone falls back to Europe Moscow without throwing`() {
        // Defence — DailySummaryScheduler-equivalent filter at
        // AbandonedBookingScheduler validates timezone upstream, but if a
        // bad value reaches the builder, render falls back to Moscow rather
        // than throwing mid-render.
        val data = baseData.copy(masterTimezone = "Mars/Olympus_Mons")
        val email = builder.buildAbandonedBookingRecoveryEmail(
            data = data,
            locale = Locale.forLanguageTag("ru"),
            deliveryId = UUID.randomUUID(),
            unsubscribeUrl = "https://qleex.com/u",
            ctaUrl = "https://qleex.com/x",
        )
        assertNotNull(email)
        assertTrue(email.htmlBody.contains("30.05.2026 14:00"), "Expected fallback to Moscow time")
    }

    @Test
    fun `intro embeds master name and service name verbatim (no double-escape)`() {
        // The intro is a server-built string with master + service interpolated,
        // then template renders it via `[[${intro}]]` (text-node escape).
        // Verify the master name appears as-is (no &lt; encoding double-trip).
        val email = builder.buildAbandonedBookingRecoveryEmail(
            data = baseData,
            locale = Locale.forLanguageTag("ru"),
            deliveryId = UUID.randomUUID(),
            unsubscribeUrl = "https://qleex.com/u",
            ctaUrl = "https://qleex.com/x",
        )
        assertTrue(email.htmlBody.contains("к мастеру Анна Тестова"))
        assertTrue(email.htmlBody.contains("«Маникюр + покрытие»"))
    }

    @Test
    fun `XSS — script tag in masterName appears HTML-escaped via template text-node escape`() {
        // The template uses `[[${masterDisplayName}]]` (text-node escape) — the
        // builder does NOT pre-escape. Template handles it. Verify a malicious
        // master name does NOT produce a live <script> tag.
        val data = baseData.copy(masterName = "<script>alert(1)</script>")
        val email = builder.buildAbandonedBookingRecoveryEmail(
            data = data,
            locale = Locale.forLanguageTag("ru"),
            deliveryId = UUID.randomUUID(),
            unsubscribeUrl = "https://qleex.com/u",
            ctaUrl = "https://qleex.com/x",
        )
        // The literal opening tag would only appear in the body if the template
        // disabled escaping on this field. Pin that it doesn't.
        // Note: a `<script>` literal CAN appear in CSS comments or other
        // template chrome — match more precisely against the master-name slot
        // by looking for "Мастер: <script>" which would only render if the
        // attack succeeded (the «От: ...» style).
        org.junit.jupiter.api.Assertions.assertFalse(
            email.htmlBody.contains(": <script>"),
            "Raw <script> in master-name slot — text-node escape not applied",
        )
        // Positive complement: escaped form is present in the slot.
        assertTrue(
            email.htmlBody.contains("&lt;script&gt;"),
            "Escaped form not present — masterName may not be reaching the template",
        )
    }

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
