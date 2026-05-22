package com.qleex.notifications.content

import com.qleex.common.outbox.BookingReassignedEventData
import com.qleex.payments.PaymentFlowProperties
import com.qleex.payments.PaymentsFeatureFlag
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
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
 * PR-18 — pins the booking-reassigned email contract.
 *
 * Critical invariants:
 *  - Both old + new salon-master names → "X → Y" arrow notation
 *  - Only new name set → "Now with Y" / "Теперь у Y" (initial assign)
 *  - Only old name set → "Was with X — now unassigned" / "Был X — мастер пока не назначен"
 *  - Both names null → returns null (defence; publisher shouldn't produce)
 *  - Pre-PR-18 events (missing serviceName / startsAt / etc) → returns null
 *    (the email handler also skips on missing clientId — belt-and-braces)
 *  - startsAtDisplay rendered in master timezone (Vladivostok master ≠ Moscow time)
 *  - serviceName / displayName flow through template `[[${...}]]` text-escape
 */
class NotificationContentBuilderBookingReassignedTest {

    private val builder = NotificationContentBuilder(
        renderer = buildRenderer(),
        legal = LegalProperties(),
        paymentsFeatureFlag = PaymentsFeatureFlag(PaymentFlowProperties(enabled = false)),
    )

    private val baseData = BookingReassignedEventData(
        bookingId = UUID.fromString("11111111-1111-1111-1111-111111111111"),
        oldSalonMasterId = UUID.fromString("22222222-2222-2222-2222-222222222222"),
        newSalonMasterId = UUID.fromString("33333333-3333-3333-3333-333333333333"),
        clientId = UUID.fromString("44444444-4444-4444-4444-444444444444"),
        masterDisplayName = "Beauty Studio",
        masterTimezone = "Europe/Moscow",
        serviceName = "Окрашивание волос",
        startsAt = Instant.parse("2026-05-30T11:00:00Z"),
        oldSalonMasterName = "Марина Тестова",
        newSalonMasterName = "Ольга Тестова",
    )

    @Test
    fun `RU — both names set, transition rendered as 'X → Y'`() {
        val email = builder.buildBookingReassignedEmail(
            data = baseData,
            locale = Locale.forLanguageTag("ru"),
            deliveryId = UUID.randomUUID(),
            unsubscribeUrl = "https://qleex.com/u",
            ctaUrl = "https://qleex.com/bookings?open=preview",
        )
        assertNotNull(email)
        assertTrue(email!!.htmlBody.contains("У вашей брони новый мастер"))
        assertTrue(email.htmlBody.contains("Beauty Studio"))
        assertTrue(email.htmlBody.contains("Окрашивание волос"))
        // Moscow +3 → 14:00 local on 30.05.2026
        assertTrue(email.htmlBody.contains("30.05.2026 14:00"))
        assertTrue(email.htmlBody.contains("Марина Тестова → Ольга Тестова"))
    }

    @Test
    fun `EN — heading, intro, CTA all switch to English`() {
        val email = builder.buildBookingReassignedEmail(
            data = baseData,
            locale = Locale.ENGLISH,
            deliveryId = UUID.randomUUID(),
            unsubscribeUrl = "https://qleex.com/u",
            ctaUrl = "https://qleex.com/x",
        )
        assertNotNull(email)
        assertTrue(email!!.htmlBody.contains("Your booking has a new master"))
        assertTrue(email.htmlBody.contains("swapped the master on your booking"))
        assertTrue(email.htmlBody.contains("Open booking"))
        assertTrue(email.htmlBody.contains("Марина Тестова → Ольга Тестова"))
    }

    @Test
    fun `only new salon-master name (initial assignment) — RU label-form to avoid declension`() {
        // PR-18 review-fix MED-3: rephrased to "Новый мастер: Y" — label form
        // avoids the genitive case requirement that "Теперь у Y" had
        // (would need "у Ольги", not "у Ольга").
        val data = baseData.copy(oldSalonMasterName = null, oldSalonMasterId = null)
        val email = builder.buildBookingReassignedEmail(
            data = data,
            locale = Locale.forLanguageTag("ru"),
            deliveryId = UUID.randomUUID(),
            unsubscribeUrl = "https://qleex.com/u",
            ctaUrl = "https://qleex.com/x",
        )
        assertNotNull(email)
        assertTrue(email!!.htmlBody.contains("Новый мастер: Ольга Тестова"))
        // No arrow notation — would otherwise render "null → Ольга".
        org.junit.jupiter.api.Assertions.assertFalse(email.htmlBody.contains("→"))
    }

    @Test
    fun `only old salon-master name (unassigned) — RU label-form to avoid declension and gender agreement`() {
        // PR-18 review-fix MED-3: rephrased to "Прежний мастер: X — мастер пока
        // не назначен" — label form avoids the masculine-gender agreement +
        // instrumental case that "Был X" had (would need "Был мастером Мариной",
        // wrong on multiple axes for a feminine-named stylist).
        val data = baseData.copy(newSalonMasterName = null, newSalonMasterId = null)
        val email = builder.buildBookingReassignedEmail(
            data = data,
            locale = Locale.forLanguageTag("ru"),
            deliveryId = UUID.randomUUID(),
            unsubscribeUrl = "https://qleex.com/u",
            ctaUrl = "https://qleex.com/x",
        )
        assertNotNull(email)
        assertTrue(email!!.htmlBody.contains("Прежний мастер: Марина Тестова — мастер пока не назначен"))
    }

    @Test
    fun `both salon-master names null — null email (defence — publisher shouldn't produce)`() {
        val data = baseData.copy(
            oldSalonMasterName = null,
            newSalonMasterName = null,
            oldSalonMasterId = null,
            newSalonMasterId = null,
        )
        val email = builder.buildBookingReassignedEmail(
            data = data,
            locale = Locale.forLanguageTag("ru"),
            deliveryId = UUID.randomUUID(),
            unsubscribeUrl = "https://qleex.com/u",
            ctaUrl = "https://qleex.com/x",
        )
        assertNull(email)
    }

    @Test
    fun `pre-PR-18 event (missing clientId) — null email (belt-and-braces — handler is the primary gate)`() {
        // PR-18 review-fix MED-2: belt-and-braces. The handler at
        // BookingEmailSmsNotificationHandler.handleBookingReassigned gates
        // on null clientId BEFORE calling the builder
        // (`val clientId = data.clientId ?: return`). This pin guarantees
        // that even if a future refactor removes the handler gate, the
        // builder won't render an email with no recipient context — null
        // clientId means "this event came from before PR-18 enriched the
        // payload", and we have no business rendering that.
        val data = baseData.copy(clientId = null)
        val email = builder.buildBookingReassignedEmail(
            data = data,
            locale = Locale.forLanguageTag("ru"),
            deliveryId = UUID.randomUUID(),
            unsubscribeUrl = "https://qleex.com/u",
            ctaUrl = "https://qleex.com/x",
        )
        assertNull(email)
    }

    @Test
    fun `pre-PR-18 event (missing serviceName) — null email (legacy outbox row stays TG-only)`() {
        // In-flight events from before the PR-18 publisher enrichment will
        // deserialize with the new fields = null. The handler already
        // early-returns on null clientId; this is the second defence.
        val data = baseData.copy(serviceName = null)
        val email = builder.buildBookingReassignedEmail(
            data = data,
            locale = Locale.forLanguageTag("ru"),
            deliveryId = UUID.randomUUID(),
            unsubscribeUrl = "https://qleex.com/u",
            ctaUrl = "https://qleex.com/x",
        )
        assertNull(email)
    }

    @Test
    fun `Vladivostok timezone — startsAt rendered in master local hours`() {
        val data = baseData.copy(
            masterTimezone = "Asia/Vladivostok",
            // 02:00 UTC = 12:00 Vladivostok (+10).
            startsAt = Instant.parse("2026-05-30T02:00:00Z"),
        )
        val email = builder.buildBookingReassignedEmail(
            data = data,
            locale = Locale.forLanguageTag("ru"),
            deliveryId = UUID.randomUUID(),
            unsubscribeUrl = "https://qleex.com/u",
            ctaUrl = "https://qleex.com/x",
        )
        assertTrue(email!!.htmlBody.contains("30.05.2026 12:00"), "Expected Vladivostok-local time, not UTC or Moscow")
    }

    @Test
    fun `XSS — script tag in salon-master name escaped via template text-node escape`() {
        // SalonMaster.displayName is operator-controlled (the salon owner
        // sets it for each stylist). Template uses `[[${transitionLine}]]`
        // text-node escape, so script-injection in displayName cannot
        // become a live DOM injection in the email client. The transitionLine
        // is built by string-interpolation in Kotlin, so escape happens at
        // template render time — pin the contract.
        val data = baseData.copy(newSalonMasterName = "<script>alert(1)</script>")
        val email = builder.buildBookingReassignedEmail(
            data = data,
            locale = Locale.forLanguageTag("ru"),
            deliveryId = UUID.randomUUID(),
            unsubscribeUrl = "https://qleex.com/u",
            ctaUrl = "https://qleex.com/x",
        )
        assertNotNull(email)
        // The literal "Марина Тестова → <script>" would only appear if the
        // transitionLine slot's escape failed.
        org.junit.jupiter.api.Assertions.assertFalse(
            email!!.htmlBody.contains("→ <script>"),
            "Raw <script> in transitionLine slot — text-node escape not applied",
        )
        // Positive: escaped form appears (proves transitionLine reaches the template).
        assertTrue(
            email.htmlBody.contains("&lt;script&gt;"),
            "Escaped form not present — transitionLine may not be reaching the template",
        )
    }

    private fun buildRenderer(): EmailTemplateRenderer {
        // 2026-05-22: switched MJML → rx (REACT_EMAIL) — see analogous note
        // in NotificationContentBuilderAbandonedBookingTest. i18n migration
        // moved heading + intro out of backend Var into i18n keys.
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
