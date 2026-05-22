package com.qleex.notifications.content

import com.qleex.common.outbox.AbandonedBookingRecoveryEventData
import com.qleex.notifications.content.EmailEngine
import com.qleex.notifications.content.EmailEngineFlag
import com.qleex.notifications.content.EmailEngineProperties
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
    fun `RU — heading, master name, service name, time in Moscow timezone, source=recovery CTA all render`() {
        val email = builder.buildAbandonedBookingRecoveryEmail(
            data = baseData,
            locale = Locale.forLanguageTag("ru"),
            deliveryId = UUID.randomUUID(),
            unsubscribeUrl = "https://qleex.com/u",
            ctaUrl = "https://qleex.com/masters/anna-testova?date=2026-05-30&service=...&source=recovery",
        )
        assertTrue(email.htmlBody.contains("Ваш слот ещё ждёт вас"))
        assertTrue(email.htmlBody.contains("Анна Тестова"))
        assertTrue(email.htmlBody.contains("Маникюр + покрытие"))
        // 11:00 UTC + Moscow (+3) = 14:00 local on 30.05.2026
        assertTrue(email.htmlBody.contains("30.05.2026 14:00"), "Expected Moscow-local time formatting")
        assertTrue(email.htmlBody.contains("Завершить бронь"))
        // PR-16 review-fix MED-3: pin that the source=recovery analytics tag
        // round-trips through the render — guards against a future refactor
        // of abandonedBookingRecoveryLink that drops or changes the source
        // param. Plain-text body uses [[${ctaUrl}]] unconditionally, so the
        // assertion is reliable across template-mode changes.
        assertTrue(email.plainBody.contains("source=recovery"), "CTA URL with source=recovery did not appear in plain-text body")
    }

    @Test
    fun `Auto-Submitted header is auto-generated (RFC 3834 — scheduler-fired, not user-action-triggered)`() {
        // PR-16 review-fix HIGH-1: this email is sent ~30 min after the user
        // abandoned the booking flow — no live request thread, no direct
        // response to a user action. RFC 3834 §5 reserves `auto-replied` for
        // direct responses; cron-like mail must use `auto-generated`. The
        // `Auto-Submitted: auto-replied` value emitted before this fix
        // would risk RFC-3834 loop-prevention rejecting the sending domain
        // and downgrading deliverability across all qleex emails.
        val email = builder.buildAbandonedBookingRecoveryEmail(
            data = baseData,
            locale = Locale.forLanguageTag("ru"),
            deliveryId = UUID.randomUUID(),
            unsubscribeUrl = "https://qleex.com/u",
            ctaUrl = "https://qleex.com/x",
        )
        org.junit.jupiter.api.Assertions.assertEquals(
            "auto-generated",
            email.headers["Auto-Submitted"],
            "Scheduler-fired email must carry Auto-Submitted: auto-generated per RFC 3834 §5",
        )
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
        assertTrue(email.htmlBody.contains("Your slot is still waiting"))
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
        // After 2026-05-22 i18n migration, intro reads
        // `Вы начинали бронировать «{0}» у мастера {1}...` — prefix is "у мастера"
        // (not "к мастеру"), with {0}=service and {1}=master.
        assertTrue(email.htmlBody.contains("у мастера Анна Тестова"))
        assertTrue(email.htmlBody.contains("«Маникюр + покрытие»"))
    }

    @Test
    fun `XSS — script tag in masterName appears HTML-escaped in BOTH slot card AND intro paragraph`() {
        // The template uses `[[${masterDisplayName}]]` and `[[${intro}]]` —
        // both text-node escape mode. The builder does NOT pre-escape.
        // PR-16 review-fix MED-1: previously this test only covered the
        // slot-card slot; if a future template edit switched `[[${intro}]]`
        // to `[(${intro})]` (raw), the slot-card escape would still pass
        // the test while the intro path opened an XSS sink. Pin both.
        val data = baseData.copy(masterName = "<script>alert(1)</script>")
        val email = builder.buildAbandonedBookingRecoveryEmail(
            data = data,
            locale = Locale.forLanguageTag("ru"),
            deliveryId = UUID.randomUUID(),
            unsubscribeUrl = "https://qleex.com/u",
            ctaUrl = "https://qleex.com/x",
        )
        // Slot-card slot: would render as "Мастер: <script>" if escape failed.
        org.junit.jupiter.api.Assertions.assertFalse(
            email.htmlBody.contains(": <script>"),
            "Raw <script> in master-name slot card — text-node escape not applied",
        )
        // Intro paragraph: would render as "к мастеру <script>" if intro escape failed.
        org.junit.jupiter.api.Assertions.assertFalse(
            email.htmlBody.contains("к мастеру <script>"),
            "Raw <script> in intro paragraph — text-node escape on intro not applied",
        )
        // Positive complement: escaped forms appear (proves both slots are reaching the template).
        assertTrue(
            email.htmlBody.contains("&lt;script&gt;"),
            "Escaped form not present — masterName may not be reaching the template at all",
        )
        assertTrue(
            email.htmlBody.contains("у мастера &lt;script&gt;"),
            "Escaped intro form not present — intro paragraph may not be reaching the template",
        )
    }

    private fun buildRenderer(): EmailTemplateRenderer {
        // 2026-05-22: switched MJML → rx (REACT_EMAIL) because the i18n migration
        // (commit 2169529) moved heading + intro out of backend Var into i18n keys.
        // MJML templates still read `[[${heading}]]` / `[[${intro}]]` (now empty
        // strings post-migration); rx templates use `<I18n k="...">` and resolve
        // the new copy correctly.
        val htmlResolver = ClassLoaderTemplateResolver().apply {
            prefix = "templates/"; suffix = ".html"; templateMode = TemplateMode.HTML
            characterEncoding = "UTF-8"; isCacheable = false; order = 1
            resolvablePatterns = setOf("email/*", "email-rx/*")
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
        val rxFlag = EmailEngineFlag(
            EmailEngineProperties().apply { this.engine = EmailEngine.REACT_EMAIL },
        )
        return EmailTemplateRenderer(engine, messageSource, rxFlag)
    }
}
