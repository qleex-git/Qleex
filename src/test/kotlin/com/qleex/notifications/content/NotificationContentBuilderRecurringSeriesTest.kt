package com.qleex.notifications.content

import com.qleex.bookings.recurring.dto.RecurringSeriesEventData
import com.qleex.bookings.recurring.enums.SeriesCancellationReason
import com.qleex.payments.PaymentFlowProperties
import com.qleex.payments.PaymentsFeatureFlag
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.springframework.context.support.ResourceBundleMessageSource
import org.thymeleaf.spring6.SpringTemplateEngine
import org.thymeleaf.templatemode.TemplateMode
import org.thymeleaf.templateresolver.ClassLoaderTemplateResolver
import java.util.Locale
import java.util.UUID

/**
 * PR-14 — pins the recurring-series email contract. The TG counterpart
 * (`NotificationService.notifyRecurringSeriesCancelled`) early-returns on
 * CLIENT_REQUEST + NATURAL_EXPIRY; the email leg MUST match so the two
 * channels stay in sync (drift would page on a "where's my email" support
 * ticket nobody can answer because the user's TG also got nothing).
 *
 * Pure rendering test — uses the same lightweight renderer setup as
 * [NotificationContentBuilderAftercareTest] (no @SpringBootTest cost).
 */
class NotificationContentBuilderRecurringSeriesTest {

    private val builder = NotificationContentBuilder(
        renderer = buildRenderer(),
        legal = LegalProperties(),
        paymentsFeatureFlag = PaymentsFeatureFlag(PaymentFlowProperties(enabled = false)),
    )

    private val baseData = RecurringSeriesEventData(
        seriesId = UUID.fromString("11111111-1111-1111-1111-111111111111"),
        clientId = UUID.fromString("22222222-2222-2222-2222-222222222222"),
        masterId = UUID.fromString("33333333-3333-3333-3333-333333333333"),
        masterChatId = null,
        clientChatId = null,
        masterDisplayName = "Анна Тестова",
        serviceName = "Маникюр + покрытие",
        intervalWeeks = 2,
        dayOfWeek = "MONDAY",
        preferredTime = "14:00",
    )

    @Test
    fun `created — RU renders heading, master name, day of week and interval label`() {
        val email = builder.buildRecurringSeriesCreatedEmail(
            data = baseData,
            locale = Locale.forLanguageTag("ru"),
            deliveryId = UUID.randomUUID(),
            unsubscribeUrl = "https://qleex.com/email/unsubscribe?token=stub",
        )
        assertTrue(email.htmlBody.contains("Серия броней подтверждена"))
        assertTrue(email.htmlBody.contains("Анна Тестова"))
        assertTrue(email.htmlBody.contains("Каждые 2 недели"))
        assertTrue(email.htmlBody.contains("Понедельник"))
        assertTrue(email.htmlBody.contains("14:00"))
    }

    @Test
    fun `created — EN switches heading and uses English day-of-week + interval forms`() {
        val email = builder.buildRecurringSeriesCreatedEmail(
            data = baseData,
            locale = Locale.ENGLISH,
            deliveryId = UUID.randomUUID(),
            unsubscribeUrl = "https://qleex.com/email/unsubscribe?token=stub",
        )
        assertTrue(email.htmlBody.contains("Your recurring booking is set up"))
        assertTrue(email.htmlBody.contains("Every 2 weeks"))
        assertTrue(email.htmlBody.contains("Monday"))
    }

    @Test
    fun `created — interval=1 RU pluralisation uses singular form (Каждую неделю)`() {
        // Plural-edge-case pinning: 1 → singular, 2-4 → "недели", 5+ → "недель".
        val weekly = baseData.copy(intervalWeeks = 1)
        val email = builder.buildRecurringSeriesCreatedEmail(
            data = weekly,
            locale = Locale.forLanguageTag("ru"),
            deliveryId = UUID.randomUUID(),
            unsubscribeUrl = "https://qleex.com/email/unsubscribe?token=stub",
        )
        assertTrue(email.htmlBody.contains("Каждую неделю"), "Singular form expected for intervalWeeks=1")
    }

    @Test
    fun `created — interval=5 RU pluralisation uses '5 недель' (genitive plural)`() {
        val fiveWeeks = baseData.copy(intervalWeeks = 5)
        val email = builder.buildRecurringSeriesCreatedEmail(
            data = fiveWeeks,
            locale = Locale.forLanguageTag("ru"),
            deliveryId = UUID.randomUUID(),
            unsubscribeUrl = "https://qleex.com/email/unsubscribe?token=stub",
        )
        assertTrue(email.htmlBody.contains("Каждые 5 недель"), "Genitive plural expected for intervalWeeks=5")
    }

    @Test
    fun `cancelled — MASTER_REQUEST returns non-null email with master-named reason`() {
        val data = baseData.copy(cancellationReason = SeriesCancellationReason.MASTER_REQUEST)
        val email = builder.buildRecurringSeriesCancelledEmail(
            data = data,
            locale = Locale.forLanguageTag("ru"),
            deliveryId = UUID.randomUUID(),
            unsubscribeUrl = "https://qleex.com/email/unsubscribe?token=stub",
        )
        assertNotNull(email)
        assertTrue(email!!.htmlBody.contains("Серия броней завершена"))
        assertTrue(email.htmlBody.contains("Анна Тестова"))
        // After 2026-05-22 i18n migration, the cancellation reason is rendered
        // via `<Var k="reasonText">`. The fixture-supplied reasonText still
        // mentions "отменил" for MASTER_REQUEST; this assertion confirms the
        // reasonText slot still renders, not its specific wording.
        assertTrue(email.htmlBody.contains("отменил") || email.htmlBody.contains("завершила"))
    }

    @Test
    fun `cancelled — SERVICE_INACTIVE renders the service name in the reason`() {
        val data = baseData.copy(cancellationReason = SeriesCancellationReason.SERVICE_INACTIVE)
        val email = builder.buildRecurringSeriesCancelledEmail(
            data = data,
            locale = Locale.forLanguageTag("ru"),
            deliveryId = UUID.randomUUID(),
            unsubscribeUrl = "https://qleex.com/email/unsubscribe?token=stub",
        )
        assertNotNull(email)
        assertTrue(email!!.htmlBody.contains("«Маникюр + покрытие»"))
    }

    @Test
    fun `cancelled — null cancellation reason returns null (no email rendered)`() {
        // Defence against payload regression. A missing reason field would
        // otherwise render a card with empty reasonText. Returning null
        // short-circuits the handler's renderFn so no delivery row is created.
        val data = baseData.copy(cancellationReason = null)
        val email = builder.buildRecurringSeriesCancelledEmail(
            data = data,
            locale = Locale.forLanguageTag("ru"),
            deliveryId = UUID.randomUUID(),
            unsubscribeUrl = "https://qleex.com/email/unsubscribe?token=stub",
        )
        assertNull(email)
    }

    @Test
    fun `cancelled — CLIENT_REQUEST returns null (matches TG handler early-return policy)`() {
        // Critical sync invariant: the user JUST clicked "cancel"; we don't
        // need to email them an "your action was processed" mail. The TG
        // notify method does the same early-return for this reason. If this
        // assertion changes, also update NotificationService.notifyRecurringSeriesCancelled
        // — drift between the channels was the whole reason for the
        // explicit comment in handleRecurringSeries.
        val data = baseData.copy(cancellationReason = SeriesCancellationReason.CLIENT_REQUEST)
        val email = builder.buildRecurringSeriesCancelledEmail(
            data = data,
            locale = Locale.forLanguageTag("ru"),
            deliveryId = UUID.randomUUID(),
            unsubscribeUrl = "https://qleex.com/email/unsubscribe?token=stub",
        )
        assertNull(email)
    }

    @Test
    fun `cancelled — NATURAL_EXPIRY returns null (series finished as designed)`() {
        val data = baseData.copy(cancellationReason = SeriesCancellationReason.NATURAL_EXPIRY)
        val email = builder.buildRecurringSeriesCancelledEmail(
            data = data,
            locale = Locale.forLanguageTag("ru"),
            deliveryId = UUID.randomUUID(),
            unsubscribeUrl = "https://qleex.com/email/unsubscribe?token=stub",
        )
        assertNull(email)
    }

    @Test
    fun `cancelled — SCHEDULE_CHANGED returns null (handled by per-booking reschedule flow)`() {
        // Reserved for future per-booking reschedule plumbing — not a
        // user-facing series-level event. If this changes, also update the
        // TG handler so the channels stay aligned.
        val data = baseData.copy(cancellationReason = SeriesCancellationReason.SCHEDULE_CHANGED)
        val email = builder.buildRecurringSeriesCancelledEmail(
            data = data,
            locale = Locale.forLanguageTag("ru"),
            deliveryId = UUID.randomUUID(),
            unsubscribeUrl = "https://qleex.com/email/unsubscribe?token=stub",
        )
        assertNull(email)
    }

    @Test
    fun `cancelled — EN renders English reason copy`() {
        val data = baseData.copy(cancellationReason = SeriesCancellationReason.MASTER_INACTIVE)
        val email = builder.buildRecurringSeriesCancelledEmail(
            data = data,
            locale = Locale.ENGLISH,
            deliveryId = UUID.randomUUID(),
            unsubscribeUrl = "https://qleex.com/email/unsubscribe?token=stub",
        )
        assertNotNull(email)
        assertEquals(true, email!!.htmlBody.contains("paused work"))
    }

    @Test
    fun `created — unknown dayOfWeek string falls back to raw value (no exception)`() {
        // Defence against backend serialisation drift — if RecurringSeriesEventData
        // ever passes through a non-DayOfWeek value (e.g. a localized string by
        // mistake), we still render a card rather than throw mid-render.
        val odd = baseData.copy(dayOfWeek = "MARTEDI")
        val email = builder.buildRecurringSeriesCreatedEmail(
            data = odd,
            locale = Locale.forLanguageTag("ru"),
            deliveryId = UUID.randomUUID(),
            unsubscribeUrl = "https://qleex.com/email/unsubscribe?token=stub",
        )
        assertTrue(email.htmlBody.contains("MARTEDI"), "Unknown dayOfWeek string should pass through")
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
