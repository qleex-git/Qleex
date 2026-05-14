package com.qleex.notifications.content

import com.qleex.bot.dto.BookingNotificationData
import com.qleex.common.outbox.DomainEventType
import com.qleex.notifications.calendar.IcsCalendarBuilder
import com.qleex.notifications.transport.postbox.PostboxProperties
import com.qleex.payments.PaymentFlowProperties
import com.qleex.payments.PaymentsFeatureFlag
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.springframework.context.support.ResourceBundleMessageSource
import org.thymeleaf.spring6.SpringTemplateEngine
import org.thymeleaf.templatemode.TemplateMode
import org.thymeleaf.templateresolver.ClassLoaderTemplateResolver
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.Locale
import java.util.UUID

/**
 * PR-19 — pins the `.ics` calendar invite attachment on booking-confirmed
 * emails sent to the CLIENT (plan §8.7). Asserts the integration through
 * NotificationContentBuilder.buildEmail (not just the IcsCalendarBuilder
 * unit, which is already covered by IcsCalendarBuilderTest).
 *
 * Critical contract:
 *  - BOOKING_CONFIRMED + role=CLIENT → email has 1 attachment, .ics format,
 *    METHOD=REQUEST, with the booking ID as UID
 *  - BOOKING_CONFIRMED + role=MASTER → no attachment (master uses dashboard)
 *  - Other event types (BOOKING_CREATED, BOOKING_CANCELLED, etc) → no
 *    attachment regardless of role (only confirmed bookings need a calendar
 *    entry)
 *  - Pre-PR-19 events without bookingId/endsAt → email goes out with no
 *    attachment (best-effort; the body still has the booking details)
 */
class NotificationContentBuilderIcsAttachmentTest {

    private val fixedClock = Clock.fixed(Instant.parse("2026-05-15T10:00:00Z"), ZoneOffset.UTC)
    private val builder = NotificationContentBuilder(
        renderer = buildRenderer(),
        legal = LegalProperties(),
        paymentsFeatureFlag = PaymentsFeatureFlag(PaymentFlowProperties(enabled = false)),
        icsCalendarBuilder = IcsCalendarBuilder(),
        postboxProperties = PostboxProperties(
            defaultFromAddress = "noreply@qleex.com",
            defaultFromName = "Qleex",
        ),
        clock = fixedClock,
    )

    private val baseData = BookingNotificationData(
        masterChatId = null,
        clientChatId = null,
        masterId = UUID.fromString("11111111-1111-1111-1111-111111111111"),
        clientId = UUID.fromString("22222222-2222-2222-2222-222222222222"),
        masterDisplayName = "Анна Тестова",
        serviceName = "Стрижка + укладка",
        startsAt = Instant.parse("2026-06-01T14:00:00Z"),
        masterTimezone = "Europe/Moscow",
        priceKopecks = 350_000L,
        bookingId = UUID.fromString("33333333-3333-3333-3333-333333333333"),
        bookingNumber = "B-1234",
        endsAt = Instant.parse("2026-06-01T15:30:00Z"),
    )

    @Test
    fun `BOOKING_CONFIRMED + CLIENT — email has exactly one ics attachment with recipient ATTENDEE`() {
        val email = builder.buildEmail(
            type = DomainEventType.BOOKING_CONFIRMED,
            data = baseData,
            role = NotificationContentBuilder.RecipientRole.CLIENT,
            locale = Locale.forLanguageTag("ru"),
            deliveryId = UUID.randomUUID(),
            unsubscribeUrl = "https://qleex.com/u",
            recipientEmail = "client@example.com",
        )
        assertNotNull(email)
        assertEquals(1, email!!.attachments.size, "Expected exactly one .ics attachment")
        val ics = email.attachments.first()
        assertTrue(ics.filename.endsWith(".ics"), "Expected .ics filename, got ${ics.filename}")
        assertTrue(ics.contentType.startsWith("text/calendar"), "Expected text/calendar content-type")
        assertTrue(ics.contentType.contains("method=REQUEST"), "Expected method=REQUEST in content-type for inline 'Add to Calendar' UI")
        // The .ics body carries the booking UID + DTSTART + DTEND.
        val body = String(ics.bytes, Charsets.UTF_8)
        assertTrue(body.contains("UID:33333333-3333-3333-3333-333333333333@qleex.com"))
        assertTrue(body.contains("DTSTART:20260601T140000Z"))
        assertTrue(body.contains("DTEND:20260601T153000Z"))
        // SUMMARY uses RU "service — master" form.
        assertTrue(body.contains("Стрижка + укладка"))
        assertTrue(body.contains("Анна Тестова"))
        // PR-19 review-fix HIGH-2: ATTENDEE line carries the actual recipient
        // email (not a sentinel). Calendar clients match this against the
        // recipient inbox to render the inline RSVP / "Add to Calendar"
        // CTA. With a wrong sentinel, every client would fall back to a
        // plain file download. Note: ATTENDEE line is folded (>75 octets)
        // so unfold first per RFC 5545 §3.1.
        val unfolded = body.replace("\r\n ", "")
        assertTrue(
            unfolded.contains("ATTENDEE") && unfolded.contains("mailto:client@example.com"),
            "ATTENDEE line missing or wrong recipient — RSVP CTA will not appear in clients",
        )
    }

    @Test
    fun `BOOKING_CONFIRMED + CLIENT but recipientEmail null — ics still attached, ATTENDEE line omitted`() {
        // PR-19 review-fix HIGH-2: when caller doesn't thread the recipient
        // email through (test fixtures, legacy callers), skip ATTENDEE
        // entirely rather than emit a sentinel that breaks the CTA.
        val email = builder.buildEmail(
            type = DomainEventType.BOOKING_CONFIRMED,
            data = baseData,
            role = NotificationContentBuilder.RecipientRole.CLIENT,
            locale = Locale.forLanguageTag("ru"),
            deliveryId = UUID.randomUUID(),
            unsubscribeUrl = "https://qleex.com/u",
            recipientEmail = null,
        )
        assertNotNull(email)
        assertEquals(1, email!!.attachments.size)
        val body = String(email.attachments.first().bytes, Charsets.UTF_8)
        // The rest of the invite still renders; only ATTENDEE is omitted.
        assertTrue(body.contains("METHOD:REQUEST"))
        assertTrue(body.contains("STATUS:CONFIRMED"))
        org.junit.jupiter.api.Assertions.assertFalse(
            body.contains("ATTENDEE"),
            "ATTENDEE line should be omitted when recipientEmail is null",
        )
    }

    @Test
    fun `BOOKING_CONFIRMED + MASTER — no attachment (master uses dashboard, not personal calendar)`() {
        val email = builder.buildEmail(
            type = DomainEventType.BOOKING_CONFIRMED,
            data = baseData,
            role = NotificationContentBuilder.RecipientRole.MASTER,
            locale = Locale.forLanguageTag("ru"),
            deliveryId = UUID.randomUUID(),
            unsubscribeUrl = "https://qleex.com/u",
        )
        // Note: the BOOKING_CONFIRMED branch in buildEmail doesn't render
        // a master-specific email shape today — the master case may yield a
        // null email or a plain client-shape one depending on dispatch
        // logic. Either way the .ics MUST NOT attach for MASTER role.
        if (email != null) {
            assertEquals(0, email.attachments.size, "Master role must not receive .ics attachment")
        }
    }

    @Test
    fun `BOOKING_CREATED — no attachment (only CONFIRMED gets calendar invite)`() {
        val email = builder.buildEmail(
            type = DomainEventType.BOOKING_CREATED,
            data = baseData,
            role = NotificationContentBuilder.RecipientRole.MASTER,
            locale = Locale.forLanguageTag("ru"),
            deliveryId = UUID.randomUUID(),
            unsubscribeUrl = "https://qleex.com/u",
        )
        assertNotNull(email)
        assertEquals(0, email!!.attachments.size)
    }

    @Test
    fun `BOOKING_CANCELLED + CLIENT — no attachment (cancelled booking should not seed a calendar entry)`() {
        val email = builder.buildEmail(
            type = DomainEventType.BOOKING_CANCELLED,
            data = baseData,
            role = NotificationContentBuilder.RecipientRole.CLIENT,
            locale = Locale.forLanguageTag("ru"),
            deliveryId = UUID.randomUUID(),
            unsubscribeUrl = "https://qleex.com/u",
        )
        assertNotNull(email)
        assertEquals(0, email!!.attachments.size)
    }

    @Test
    fun `pre-PR-19 event (missing endsAt) — email ships with no attachment, not blocked`() {
        // Best-effort: the body still has the booking details. Skipping
        // the .ics is preferable to failing the whole send.
        val data = baseData.copy(endsAt = null)
        val email = builder.buildEmail(
            type = DomainEventType.BOOKING_CONFIRMED,
            data = data,
            role = NotificationContentBuilder.RecipientRole.CLIENT,
            locale = Locale.forLanguageTag("ru"),
            deliveryId = UUID.randomUUID(),
            unsubscribeUrl = "https://qleex.com/u",
        )
        assertNotNull(email)
        assertEquals(0, email!!.attachments.size)
    }

    @Test
    fun `pre-PR-19 event (missing bookingId) — email ships with no attachment`() {
        // Same defence as missing endsAt — bookingId is required for the
        // .ics UID, and skipping is preferable to a synthetic UUID that
        // would break reschedule/cancel update semantics.
        val data = baseData.copy(bookingId = null)
        val email = builder.buildEmail(
            type = DomainEventType.BOOKING_CONFIRMED,
            data = data,
            role = NotificationContentBuilder.RecipientRole.CLIENT,
            locale = Locale.forLanguageTag("ru"),
            deliveryId = UUID.randomUUID(),
            unsubscribeUrl = "https://qleex.com/u",
        )
        assertNotNull(email)
        assertEquals(0, email!!.attachments.size)
    }

    @Test
    fun `EN locale — SUMMARY uses 'service with master' form (no em-dash)`() {
        val email = builder.buildEmail(
            type = DomainEventType.BOOKING_CONFIRMED,
            data = baseData,
            role = NotificationContentBuilder.RecipientRole.CLIENT,
            locale = Locale.ENGLISH,
            deliveryId = UUID.randomUUID(),
            unsubscribeUrl = "https://qleex.com/u",
        )
        assertNotNull(email)
        val body = String(email!!.attachments.first().bytes, Charsets.UTF_8)
        assertTrue(body.contains("Стрижка + укладка with Анна Тестова"))
    }

    @Test
    fun `builder without IcsCalendarBuilder injected — gracefully skips attachment`() {
        // Test-fixture path: a NotificationContentBuilder constructed
        // without the .ics dep should NOT crash on BOOKING_CONFIRMED.
        // This pins the test-fixture compatibility shim.
        val noIcsBuilder = NotificationContentBuilder(
            renderer = buildRenderer(),
            legal = LegalProperties(),
            paymentsFeatureFlag = PaymentsFeatureFlag(PaymentFlowProperties(enabled = false)),
            // icsCalendarBuilder, postboxProperties, clock all default to null.
        )
        val email = noIcsBuilder.buildEmail(
            type = DomainEventType.BOOKING_CONFIRMED,
            data = baseData,
            role = NotificationContentBuilder.RecipientRole.CLIENT,
            locale = Locale.forLanguageTag("ru"),
            deliveryId = UUID.randomUUID(),
            unsubscribeUrl = "https://qleex.com/u",
        )
        assertNotNull(email)
        assertEquals(0, email!!.attachments.size, "Builder without .ics dep should produce empty attachment list")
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
