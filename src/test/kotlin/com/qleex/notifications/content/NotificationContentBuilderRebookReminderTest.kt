package com.qleex.notifications.content

import com.qleex.payments.PaymentFlowProperties
import com.qleex.payments.PaymentsFeatureFlag
import com.qleex.retention.dto.RebookReminderEventData
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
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
 * Batch 3 Инкр.6 — pins the win-back rebook-reminder email contract (the EMAIL
 * leg added to the automated rebook engine; Inbox/Telegram/Push are covered by
 * `RebookNotificationHandlerTest`). Mirrors
 * [NotificationContentBuilderAbandonedBookingTest] — both are scheduler-fired
 * retention emails.
 *
 * Critical invariants:
 *  - `nextSlotAt` rendered in the master's timezone (the recommended slot is a
 *    master-local time; the client must see it in the same zone or arrive at
 *    the wrong hour).
 *  - Unknown timezone → Europe/Moscow fallback, no throw.
 *  - Nullable `serviceName` / `nextSlotAt` fall back to neutral display strings
 *    so the InfoCard rows are never blank.
 *  - `auto-generated` Auto-Submitted header (RFC 3834 §5 — cron-fired).
 *  - masterDisplayName text-node-escaped (operator-controlled value).
 */
class NotificationContentBuilderRebookReminderTest {

    private val builder = NotificationContentBuilder(
        renderer = buildRenderer(),
        legal = LegalProperties(),
        paymentsFeatureFlag = PaymentsFeatureFlag(PaymentFlowProperties(enabled = false)),
    )

    private val baseData = RebookReminderEventData(
        reminderId = UUID.fromString("11111111-1111-1111-1111-111111111111"),
        clientId = UUID.fromString("22222222-2222-2222-2222-222222222222"),
        clientChatId = null,
        clientTimezone = null,
        masterId = UUID.fromString("33333333-3333-3333-3333-333333333333"),
        masterProfileId = UUID.fromString("44444444-4444-4444-4444-444444444444"),
        masterDisplayName = "Анна Тестова",
        masterSlug = "anna-testova",
        serviceId = UUID.fromString("55555555-5555-5555-5555-555555555555"),
        serviceName = "Маникюр + покрытие",
        // 11:00 UTC + Moscow (+3) = 14:00 local on 30.05.2026.
        nextSlotAt = Instant.parse("2026-05-30T11:00:00Z"),
        overdueDays = 45,
        masterTimezone = "Europe/Moscow",
        deepLinkUrl = "https://qleex.com/masters/anna-testova?source=rebook",
    )

    @Test
    fun `RU — heading, master, service, Moscow-local slot, and book-again CTA all render`() {
        val email = build(Locale.forLanguageTag("ru"))
        assertTrue(email.htmlBody.contains("Готовы к следующему визиту?"))
        assertTrue(email.htmlBody.contains("Анна Тестова"))
        assertTrue(email.htmlBody.contains("Маникюр + покрытие"))
        assertTrue(email.htmlBody.contains("30.05.2026 14:00"), "Expected Moscow-local slot time")
        assertTrue(email.htmlBody.contains("Записаться снова"))
        // CTA deep-link round-trips through the plain-text [[${ctaUrl}]].
        assertTrue(email.plainBody.contains("source=rebook"), "CTA deep-link absent from plain-text body")
        // Unsubscribe-footer label is locale-correct (real send path through the pipeline).
        assertTrue(email.htmlBody.contains("Настроить уведомления"))
        // 38-ФЗ RETENTION purpose-disclosure (not the generic ENGAGEMENT "служебное письмо").
        assertTrue(email.htmlBody.contains("давно не были на записи"), "Expected RETENTION purpose-disclosure")
    }

    @Test
    fun `EN — heading, CTA and slot label switch to English`() {
        val email = build(Locale.ENGLISH)
        assertTrue(email.htmlBody.contains("Ready for your next visit?"))
        assertTrue(email.htmlBody.contains("Book again"))
        assertTrue(email.htmlBody.contains("30.05.2026 14:00"))
        // EN recipients get the English footer label, not the RU one (the fixed pipeline bug).
        assertTrue(email.htmlBody.contains("Manage notifications"))
        assertFalse(email.htmlBody.contains("Настроить уведомления"), "EN email must not carry the RU footer label")
        // RETENTION purpose-disclosure in English (apostrophe is HTML-escaped, so match the tail).
        assertTrue(email.htmlBody.contains("been a while since your last visit"))
    }

    @Test
    fun `Auto-Submitted header is auto-generated (RFC 3834 — cron-fired)`() {
        val email = build(Locale.forLanguageTag("ru"))
        assertEquals(
            "auto-generated",
            email.headers["Auto-Submitted"],
            "Scheduler-fired email must carry Auto-Submitted: auto-generated per RFC 3834 §5",
        )
    }

    @Test
    fun `null serviceName falls back to a neutral label (RU + EN)`() {
        val data = baseData.copy(serviceName = null)
        assertTrue(buildWith(data, Locale.forLanguageTag("ru")).htmlBody.contains("Ваша услуга"))
        assertTrue(buildWith(data, Locale.ENGLISH).htmlBody.contains("Your usual service"))
        // Blank (not just null) also falls back.
        assertTrue(buildWith(baseData.copy(serviceName = "  "), Locale.forLanguageTag("ru")).htmlBody.contains("Ваша услуга"))
    }

    @Test
    fun `null nextSlotAt falls back to a neutral time label (RU + EN)`() {
        val data = baseData.copy(nextSlotAt = null)
        assertTrue(buildWith(data, Locale.forLanguageTag("ru")).htmlBody.contains("Удобное для вас время"))
        assertTrue(buildWith(data, Locale.ENGLISH).htmlBody.contains("A time that suits you"))
    }

    @Test
    fun `slot rendered in master's timezone, not Moscow (Vladivostok)`() {
        // 01:00 UTC = 11:00 Vladivostok (+10). A Moscow render would show 04:00.
        val data = baseData.copy(masterTimezone = "Asia/Vladivostok", nextSlotAt = Instant.parse("2026-05-30T01:00:00Z"))
        assertTrue(buildWith(data, Locale.forLanguageTag("ru")).htmlBody.contains("30.05.2026 11:00"), "Expected Vladivostok-local time")
    }

    @Test
    fun `unknown master timezone falls back to Europe Moscow without throwing`() {
        val data = baseData.copy(masterTimezone = "Mars/Olympus_Mons")
        val email = buildWith(data, Locale.forLanguageTag("ru"))
        assertNotNull(email)
        assertTrue(email.htmlBody.contains("30.05.2026 14:00"), "Expected Moscow fallback time")
    }

    @Test
    fun `XSS — script tag in masterDisplayName is HTML-escaped in the slot card`() {
        val data = baseData.copy(masterDisplayName = "<script>alert(1)</script>")
        val email = buildWith(data, Locale.forLanguageTag("ru"))
        assertFalse(email.htmlBody.contains(": <script>"), "Raw <script> in master slot — text-node escape not applied")
        assertTrue(email.htmlBody.contains("&lt;script&gt;"), "Escaped form absent — masterDisplayName may not reach the template")
    }

    private fun build(locale: Locale) = buildWith(baseData, locale)

    private fun buildWith(data: RebookReminderEventData, locale: Locale) = builder.buildRebookReminderEmail(
        data = data,
        locale = locale,
        deliveryId = UUID.randomUUID(),
        unsubscribeUrl = "https://qleex.com/u",
        ctaUrl = data.deepLinkUrl,
    )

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
