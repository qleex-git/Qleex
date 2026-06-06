package com.qleex.notifications.content

import com.qleex.common.outbox.DailySummaryBookingItem
import com.qleex.common.outbox.DailySummaryEventData
import com.qleex.payments.PaymentFlowProperties
import com.qleex.payments.PaymentsFeatureFlag
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.springframework.context.support.ResourceBundleMessageSource
import org.thymeleaf.spring6.SpringTemplateEngine
import org.thymeleaf.templatemode.TemplateMode
import org.thymeleaf.templateresolver.ClassLoaderTemplateResolver
import java.time.Instant
import java.time.LocalDate
import java.util.Locale
import java.util.UUID

/**
 * PR-15 — pins the daily-summary email contract. The list iteration is the
 * first variable-length list in any Qleex template — verify that:
 *
 *  - Multiple bookings render iterated rows (not just the first)
 *  - Empty bookings → null email (defence — scheduler also early-returns)
 *  - "First booking in N min" hint is computed off the injected `now` (not
 *    Instant.now()) so the snapshot test isn't flapping on every CI run
 *  - Free-form fields (clientName, clientRequest, serviceName, masterName,
 *    bookingNumber) are HTML-escaped before reaching the template — defence
 *    against a future master-side input that could otherwise smuggle markup
 *    into the digest
 *  - RU plural for "запись/записи/записей" is correct at boundaries
 */
class NotificationContentBuilderDailySummaryTest {

    private val builder = NotificationContentBuilder(
        renderer = buildRenderer(),
        legal = LegalProperties(),
        paymentsFeatureFlag = PaymentsFeatureFlag(PaymentFlowProperties(enabled = false)),
    )

    private val fixedNow: Instant = Instant.parse("2026-05-15T07:00:00Z")
    private val fixedDeliveryId: UUID = UUID.fromString("aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee")

    private fun bookingItem(
        time: Instant = Instant.parse("2026-05-15T08:30:00Z"),
        bookingNumber: String = "B-2031",
        serviceName: String = "Маникюр",
        clientName: String? = "Иван Тестов",
        clientRequest: String? = null,
    ) = DailySummaryBookingItem(
        bookingId = UUID.randomUUID(),
        bookingNumber = bookingNumber,
        startsAt = time,
        serviceName = serviceName,
        clientName = clientName,
        clientRequest = clientRequest,
    )

    private fun baseData(bookings: List<DailySummaryBookingItem>) = DailySummaryEventData(
        masterId = UUID.fromString("11111111-1111-1111-1111-111111111111"),
        masterChatId = null,
        masterName = "Анна Тестова",
        masterTimezone = "Europe/Moscow",
        date = LocalDate.parse("2026-05-15"),
        bookings = bookings,
        firstBookingStartsAt = bookings.firstOrNull()?.startsAt,
        bookingCount = bookings.size,
    )

    @Test
    fun `RU — three bookings render three iterated rows with time, number, service, client`() {
        val data = baseData(
            listOf(
                bookingItem(time = Instant.parse("2026-05-15T07:00:00Z"), bookingNumber = "B-1", serviceName = "Маникюр", clientName = "Иван"),
                bookingItem(time = Instant.parse("2026-05-15T09:30:00Z"), bookingNumber = "B-2", serviceName = "Окрашивание", clientName = "Мария"),
                bookingItem(time = Instant.parse("2026-05-15T13:00:00Z"), bookingNumber = "B-3", serviceName = "Стрижка", clientName = "Ольга"),
            ),
        )
        val email = builder.buildDailySummaryEmail(
            data = data,
            locale = Locale.forLanguageTag("ru"),
            deliveryId = fixedDeliveryId,
            unsubscribeUrl = "https://qleex.com/email/unsubscribe?token=stub",
            ctaUrl = "https://master.qleex.com/master/bookings?date=2026-05-15",
            now = fixedNow,
        )
        assertNotNull(email)
        // Each row must render its time and booking number.
        assertTrue(email!!.htmlBody.contains("B-1"))
        assertTrue(email.htmlBody.contains("B-2"))
        assertTrue(email.htmlBody.contains("B-3"))
        assertTrue(email.htmlBody.contains("Маникюр"))
        assertTrue(email.htmlBody.contains("Окрашивание"))
        assertTrue(email.htmlBody.contains("Стрижка"))
        assertTrue(email.htmlBody.contains("Иван"))
        assertTrue(email.htmlBody.contains("Мария"))
        assertTrue(email.htmlBody.contains("Ольга"))
    }

    @Test
    fun `empty bookings list returns null (defence — scheduler also early-returns)`() {
        val data = baseData(emptyList())
        val email = builder.buildDailySummaryEmail(
            data = data,
            locale = Locale.forLanguageTag("ru"),
            deliveryId = fixedDeliveryId,
            unsubscribeUrl = "https://qleex.com/email/unsubscribe?token=stub",
            ctaUrl = "https://master.qleex.com/master/bookings",
            now = fixedNow,
        )
        assertNull(email)
    }

    @Test
    fun `first booking hint uses injected now — not Instant·now() — for deterministic snapshots`() {
        // 2026-05-22 (commit ddd4079): hint changed from relative ("через 1ч 30мин")
        // to concrete local time ("Первая запись в HH:MM") per user feedback —
        // relative goes stale when the email sits in the inbox.
        // First booking at fixedNow (2026-05-15T07:00Z) + 90 min = 08:30 UTC,
        // formatted in master's tz (default Europe/Moscow, UTC+3) → 11:30.
        // Determinism contract: the rendered time is computed off the injected
        // `now`, not Instant.now() — so snapshots don't flap on every CI run.
        val first = fixedNow.plusSeconds(90 * 60)
        val data = baseData(listOf(bookingItem(time = first))).copy(firstBookingStartsAt = first)
        val email = builder.buildDailySummaryEmail(
            data = data,
            locale = Locale.forLanguageTag("ru"),
            deliveryId = fixedDeliveryId,
            unsubscribeUrl = "https://qleex.com/email/unsubscribe?token=stub",
            ctaUrl = "https://master.qleex.com/master/bookings",
            now = fixedNow,
        )
        assertTrue(
            email!!.htmlBody.contains("Первая запись в 11:30"),
            "Expected 'Первая запись в 11:30' (concrete local time computed from injected now)",
        )
    }

    @Test
    fun `first booking hint suppressed when first booking is in the past (negative duration)`() {
        // Defence: master timezone in 07:00 window, but first booking at
        // 06:00 wall-clock. Don't render "First booking in -60 min".
        val first = fixedNow.minusSeconds(60 * 60)
        val data = baseData(listOf(bookingItem(time = first))).copy(firstBookingStartsAt = first)
        val email = builder.buildDailySummaryEmail(
            data = data,
            locale = Locale.forLanguageTag("ru"),
            deliveryId = fixedDeliveryId,
            unsubscribeUrl = "https://qleex.com/email/unsubscribe?token=stub",
            ctaUrl = "https://master.qleex.com/master/bookings",
            now = fixedNow,
        )
        // Negative duration must not render — the firstBookingHint should be
        // null and the template's `<span th:if>` should produce empty content.
        assertFalse(email!!.htmlBody.contains("через -"))
        assertFalse(email.htmlBody.contains("in -"))
    }

    @Test
    fun `last booking row has padding-only style (no border-bottom — bStat·last suppression works)`() {
        // PR-15 review-fix MED-4: pin the bStat.last conditional so a refactor
        // that hardcodes the border style on every row would surface here.
        // Asserts the LAST row's <div> uses the padding-only style.
        val data = baseData(
            listOf(
                bookingItem(time = Instant.parse("2026-05-15T07:00:00Z"), bookingNumber = "ROW-FIRST"),
                bookingItem(time = Instant.parse("2026-05-15T09:00:00Z"), bookingNumber = "ROW-MIDDLE"),
                bookingItem(time = Instant.parse("2026-05-15T11:00:00Z"), bookingNumber = "ROW-LAST"),
            ),
        )
        val email = builder.buildDailySummaryEmail(
            data = data,
            locale = Locale.forLanguageTag("ru"),
            deliveryId = fixedDeliveryId,
            unsubscribeUrl = "https://qleex.com/email/unsubscribe?token=stub",
            ctaUrl = "https://master.qleex.com/master/bookings",
            now = fixedNow,
        )
        // First + middle rows have the border-bottom; last row does NOT.
        // The substring "padding: 8px 0; border-bottom" must appear EXACTLY twice
        // (the two non-last rows), and the bare "padding: 8px 0;\"" (closing
        // quote, no border) must appear once (the last row). Padding is 8px in the
        // react-email row template (daily-summary.tsx) — was 6px under MJML.
        val withBorder = "padding: 8px 0; border-bottom"
        val withoutBorder = "padding: 8px 0;\""
        val borderCount = email!!.htmlBody.split(withBorder).size - 1
        val noBorderCount = email.htmlBody.split(withoutBorder).size - 1
        org.junit.jupiter.api.Assertions.assertEquals(2, borderCount, "Expected 2 rows with border-bottom (first + middle)")
        org.junit.jupiter.api.Assertions.assertEquals(1, noBorderCount, "Expected exactly 1 row without border-bottom (last)")
    }

    @Test
    fun `XSS — single quote in clientName is escaped (event-handler attribute vector)`() {
        // PR-15 review-fix MED-5: pin that HtmlUtils.htmlEscape encodes single
        // quotes (`'` → `&#39;`). The bookings rows use raw render
        // `[(${b.clientLine})]`, so if the escape utility ever stops encoding
        // quotes, a name like `'; onclick='alert(1)` would inject an attribute
        // vector. Same defence as NotificationContentBuilderAftercareTest:106.
        val data = baseData(
            listOf(bookingItem(clientName = "'; onclick='alert(1)")),
        )
        val email = builder.buildDailySummaryEmail(
            data = data,
            locale = Locale.forLanguageTag("ru"),
            deliveryId = fixedDeliveryId,
            unsubscribeUrl = "https://qleex.com/email/unsubscribe?token=stub",
            ctaUrl = "https://master.qleex.com/master/bookings",
            now = fixedNow,
        )
        assertTrue(
            email!!.htmlBody.contains("&#39;") || email.htmlBody.contains("&apos;"),
            "Single quote was not HTML-encoded — Spring's HtmlUtils contract changed",
        )
    }

    @Test
    fun `XSS — clientName with script tag is escaped, raw script does not appear in HTML`() {
        val data = baseData(
            listOf(bookingItem(clientName = "<script>alert(1)</script>", clientRequest = "<img onerror=alert(2) src=x>")),
        )
        val email = builder.buildDailySummaryEmail(
            data = data,
            locale = Locale.forLanguageTag("ru"),
            deliveryId = fixedDeliveryId,
            unsubscribeUrl = "https://qleex.com/email/unsubscribe?token=stub",
            ctaUrl = "https://master.qleex.com/master/bookings",
            now = fixedNow,
        )
        assertFalse(email!!.htmlBody.contains("<script>"), "Raw <script> tag leaked into HTML")
        assertFalse(email.htmlBody.contains("<img onerror=alert"), "Raw <img onerror> attack payload leaked")
        // Escaped form should appear (proves clientName/clientRequest are reaching the template).
        assertTrue(email.htmlBody.contains("&lt;script&gt;"), "Escaped clientName not present — server-side escape may be missing")
    }

    @Test
    fun `RU plural — bookingCount=1 uses singular 'запись'`() {
        val data = baseData(listOf(bookingItem(time = fixedNow.plusSeconds(60))))
        val email = builder.buildDailySummaryEmail(
            data = data,
            locale = Locale.forLanguageTag("ru"),
            deliveryId = fixedDeliveryId,
            unsubscribeUrl = "https://qleex.com/email/unsubscribe?token=stub",
            ctaUrl = "https://master.qleex.com/master/bookings",
            now = fixedNow,
        )
        assertTrue(email!!.htmlBody.contains("Сегодня 1 запись"))
    }

    @Test
    fun `RU plural — bookingCount=3 uses plural 'записи'`() {
        val data = baseData(List(3) { bookingItem(time = fixedNow.plusSeconds(60L * (it + 1))) })
        val email = builder.buildDailySummaryEmail(
            data = data,
            locale = Locale.forLanguageTag("ru"),
            deliveryId = fixedDeliveryId,
            unsubscribeUrl = "https://qleex.com/email/unsubscribe?token=stub",
            ctaUrl = "https://master.qleex.com/master/bookings",
            now = fixedNow,
        )
        assertTrue(email!!.htmlBody.contains("Сегодня 3 записи"))
    }

    @Test
    fun `RU plural — bookingCount=5 uses genitive plural 'записей'`() {
        val data = baseData(List(5) { bookingItem(time = fixedNow.plusSeconds(60L * (it + 1))) })
        val email = builder.buildDailySummaryEmail(
            data = data,
            locale = Locale.forLanguageTag("ru"),
            deliveryId = fixedDeliveryId,
            unsubscribeUrl = "https://qleex.com/email/unsubscribe?token=stub",
            ctaUrl = "https://master.qleex.com/master/bookings",
            now = fixedNow,
        )
        assertTrue(email!!.htmlBody.contains("Сегодня 5 записей"))
    }

    @Test
    fun `RU plural — bookingCount=11 uses genitive plural (teens special case)`() {
        // Critical edge: 11 ends in 1 but should NOT use singular "запись".
        // 11..14 always take genitive plural "записей".
        val data = baseData(List(11) { bookingItem(time = fixedNow.plusSeconds(60L * (it + 1))) })
        val email = builder.buildDailySummaryEmail(
            data = data,
            locale = Locale.forLanguageTag("ru"),
            deliveryId = fixedDeliveryId,
            unsubscribeUrl = "https://qleex.com/email/unsubscribe?token=stub",
            ctaUrl = "https://master.qleex.com/master/bookings",
            now = fixedNow,
        )
        assertTrue(email!!.htmlBody.contains("Сегодня 11 записей"), "11 should use 'записей', not 'запись'")
    }

    @Test
    fun `RU plural — bookingCount=21 uses singular 'запись' (compound 1)`() {
        val data = baseData(List(21) { bookingItem(time = fixedNow.plusSeconds(60L * (it + 1))) })
        val email = builder.buildDailySummaryEmail(
            data = data,
            locale = Locale.forLanguageTag("ru"),
            deliveryId = fixedDeliveryId,
            unsubscribeUrl = "https://qleex.com/email/unsubscribe?token=stub",
            ctaUrl = "https://master.qleex.com/master/bookings",
            now = fixedNow,
        )
        assertTrue(email!!.htmlBody.contains("Сегодня 21 запись"), "21 should use 'запись' (compound ending in 1)")
    }

    @Test
    fun `EN — uses singular 'booking' for count=1, 'bookings' otherwise`() {
        val one = baseData(listOf(bookingItem(time = fixedNow.plusSeconds(60))))
        val emailOne = builder.buildDailySummaryEmail(one, Locale.ENGLISH, fixedDeliveryId, "https://qleex.com/u", "https://m.qleex.com/b", fixedNow)
        assertTrue(emailOne!!.htmlBody.contains("Today: 1 booking"))

        val three = baseData(List(3) { bookingItem(time = fixedNow.plusSeconds(60L * (it + 1))) })
        val emailThree = builder.buildDailySummaryEmail(three, Locale.ENGLISH, fixedDeliveryId, "https://qleex.com/u", "https://m.qleex.com/b", fixedNow)
        assertTrue(emailThree!!.htmlBody.contains("Today: 3 bookings"))
    }

    @Test
    fun `client request appears alongside name when present`() {
        val data = baseData(
            listOf(bookingItem(clientName = "Иван", clientRequest = "Принесёт собственный лак")),
        )
        val email = builder.buildDailySummaryEmail(
            data = data,
            locale = Locale.forLanguageTag("ru"),
            deliveryId = fixedDeliveryId,
            unsubscribeUrl = "https://qleex.com/email/unsubscribe?token=stub",
            ctaUrl = "https://master.qleex.com/master/bookings",
            now = fixedNow,
        )
        assertTrue(email!!.htmlBody.contains("Иван · Принесёт собственный лак"))
    }

    @Test
    fun `null client name falls back to localized 'Клиент' or 'Client'`() {
        val ruData = baseData(listOf(bookingItem(clientName = null)))
        val ruEmail = builder.buildDailySummaryEmail(ruData, Locale.forLanguageTag("ru"), fixedDeliveryId, "https://qleex.com/u", "https://m.qleex.com/b", fixedNow)
        assertTrue(ruEmail!!.htmlBody.contains("Клиент"))

        val enEmail = builder.buildDailySummaryEmail(ruData, Locale.ENGLISH, fixedDeliveryId, "https://qleex.com/u", "https://m.qleex.com/b", fixedNow)
        assertTrue(enEmail!!.htmlBody.contains("Client"))
    }

    @Test
    fun `unknown master timezone falls back to Europe Moscow without throwing`() {
        val data = baseData(listOf(bookingItem(time = Instant.parse("2026-05-15T08:30:00Z")))).copy(masterTimezone = "Mars/Olympus_Mons")
        val email = builder.buildDailySummaryEmail(
            data = data,
            locale = Locale.forLanguageTag("ru"),
            deliveryId = fixedDeliveryId,
            unsubscribeUrl = "https://qleex.com/email/unsubscribe?token=stub",
            ctaUrl = "https://master.qleex.com/master/bookings",
            now = fixedNow,
        )
        assertNotNull(email)
        // 08:30 UTC + Moscow (+3) = 11:30 local.
        assertTrue(email!!.htmlBody.contains("11:30"))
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
