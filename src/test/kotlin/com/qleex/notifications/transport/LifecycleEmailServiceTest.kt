package com.qleex.notifications.transport

import com.qleex.notifications.content.EmailContent
import com.qleex.notifications.content.EmailTemplateRenderer
import com.qleex.notifications.content.LegalProperties
import com.qleex.notifications.delivery.DeliveryResult
import com.qleex.notifications.delivery.EmailDeliveryService
import com.qleex.notifications.email.SignInAlertReason
import com.qleex.notifications.transport.postbox.PostboxProperties
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.mock
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import java.time.Instant
import java.util.Locale

/**
 * PR-40 audit T1/T2 follow-up — bootstrap unit test for [LifecycleEmailService].
 *
 * 13 send methods funnel into one private `send(template, …)` that ships
 * UNTRACKED config-set unconditionally. Tests pin:
 *  - All lifecycle sends use TRANSACTIONAL_UNTRACKED (security-class
 *    discipline; Open/Click tracking on password-changed / account-locked /
 *    OTP-style emails would log a sensitive trail regardless of
 *    ANALYTICS consent — Invariant 1 of the email plan).
 *  - SignInAlertReason branches produce DIFFERENT copy for NEW_DEVICE
 *    vs UNFAMILIAR_LOCATION on the shared template (PR-37 §9.5).
 *  - Render errors increment `email.render.error{template,reason}`
 *    and bubble up to the caller (per the PR-32 metric contract).
 *  - Gift-card-activated NO LONGER passes a `reasonForReceipt` override —
 *    the GIFT_CARD_RECIPIENT category handles that auto-inject path now
 *    (PR-32 review-fix LOW-2 regression guard).
 */
class LifecycleEmailServiceTest {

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
        accessKey = "ak",
        secretKey = "sk",
        webhookSecret = "wh",
        defaultFromAddress = "noreply@qleex.com",
        defaultFromName = "Qleex",
        replyToAddress = "support@qleex.com",
    )
    private val meterRegistry = SimpleMeterRegistry()

    private val service = LifecycleEmailService(renderer, emailDeliveryService, legal, postbox, meterRegistry)

    @BeforeEach
    fun setUp() {
        whenever(renderer.render(any())).thenReturn(
            EmailContent(
                subject = "subject",
                htmlBody = "<html>body</html>",
                plainBody = "body",
                previewText = "preview",
                headers = mapOf("X-Qleex-Template" to "any"),
            ),
        )
        whenever(emailDeliveryService.send(any(), any())).thenReturn(DeliveryResult.Sent("msg-1"))
    }

    @Test
    fun `sendPasswordChanged uses TRANSACTIONAL_UNTRACKED (security-class discipline)`() {
        service.sendPasswordChanged(
            to = "user@example.com",
            locale = Locale.forLanguageTag("ru"),
            changedAt = Instant.parse("2026-05-15T12:00:00Z"),
            requesterContext = "Safari, Москва",
            recoveryUrl = "https://qleex.com/auth/recover",
        )

        val out = argumentCaptor<OutgoingEmail>()
        verify(emailDeliveryService).send(out.capture(), any())
        assertEquals(ConfigurationSet.TRANSACTIONAL_UNTRACKED, out.firstValue.configurationSet)
    }

    @Test
    fun `sendAccountLocked uses TRANSACTIONAL_UNTRACKED and ACCOUNT_LOCKED eventType`() {
        // PR-31 §9.4. Pinning here so a future refactor that moved this
        // through the generic send path can't accidentally enable tracking.
        service.sendAccountLocked(
            to = "user@example.com",
            locale = Locale.forLanguageTag("ru"),
            lockedUntil = Instant.parse("2026-05-15T13:00:00Z"),
            recoveryUrl = "https://qleex.com/auth/recover",
        )

        val out = argumentCaptor<OutgoingEmail>()
        val eventType = argumentCaptor<String>()
        verify(emailDeliveryService).send(out.capture(), eventType.capture())
        assertEquals(ConfigurationSet.TRANSACTIONAL_UNTRACKED, out.firstValue.configurationSet)
        assertEquals("ACCOUNT_LOCKED", eventType.firstValue)
    }

    @Test
    fun `sendNewDeviceLogin NEW_DEVICE vs UNFAMILIAR_LOCATION produce different heading and intro (PR-37 §9-5)`() {
        // The two SignInAlertReason variants share template `new-device-login`
        // but ship distinct copy. Verify by inspecting the renderer model.
        val signInAt = Instant.parse("2026-05-15T12:00:00Z")
        service.sendNewDeviceLogin(
            to = "user@example.com",
            locale = Locale.forLanguageTag("ru"),
            deviceLabel = "iPhone · Safari",
            locationLabel = "Москва",
            signInAt = signInAt,
            recoveryUrl = "https://qleex.com/profile/security",
            reason = SignInAlertReason.NEW_DEVICE,
        )
        service.sendNewDeviceLogin(
            to = "user@example.com",
            locale = Locale.forLanguageTag("ru"),
            deviceLabel = "iPhone · Safari",
            locationLabel = "Воронеж",
            signInAt = signInAt,
            recoveryUrl = "https://qleex.com/profile/security",
            reason = SignInAlertReason.UNFAMILIAR_LOCATION,
        )

        val inputs = argumentCaptor<EmailTemplateRenderer.RenderInput>()
        verify(renderer, org.mockito.kotlin.times(2)).render(inputs.capture())
        // PR-40 review LOW-4 — pin the template name. Both variants
        // share the SAME template; a typo in either call site would
        // produce a render-time exception in production but silently
        // pass model-only assertions.
        assertEquals("new-device-login", inputs.firstValue.template)
        assertEquals("new-device-login", inputs.secondValue.template)
        val newDeviceModel = inputs.firstValue.model
        val unfamiliarModel = inputs.secondValue.model
        // 2026-05-22: post-i18n migration, heading + intro are no longer set
        // as Var on the model — the rx template resolves them from i18n keys
        // (newDeviceLogin.heading.newDevice vs .unfamiliarLocation) via the
        // `isUnfamiliarLocation` boolean flag. Assert the discriminator flag
        // differs between the two variants instead.
        assertNotEquals(
            newDeviceModel["isUnfamiliarLocation"], unfamiliarModel["isUnfamiliarLocation"],
            "NEW_DEVICE and UNFAMILIAR_LOCATION must produce different isUnfamiliarLocation flag",
        )
        // PR-37 review LOW-1: UNFAMILIAR also uses a softer CTA label.
        assertNotEquals(
            newDeviceModel["ctaLabel"], unfamiliarModel["ctaLabel"],
            "UNFAMILIAR_LOCATION CTA must differ from 'Это был не я' to avoid copy tension",
        )
    }

    @Test
    fun `sendNewDeviceLogin defaults to NEW_DEVICE reason`() {
        // Backward-compat: callers that don't pass `reason` should keep
        // the original NEW_DEVICE behaviour.
        service.sendNewDeviceLogin(
            to = "user@example.com",
            locale = Locale.forLanguageTag("en"),
            deviceLabel = "Mac · Firefox",
            locationLabel = "Moscow",
            signInAt = Instant.parse("2026-05-15T12:00:00Z"),
            recoveryUrl = "https://qleex.com/profile/security",
        )

        val input = argumentCaptor<EmailTemplateRenderer.RenderInput>()
        verify(renderer).render(input.capture())
        assertEquals("new-device-login", input.firstValue.template)
        // 2026-05-22: heading moved to i18n (newDeviceLogin.heading.newDevice).
        // The default (no `reason` arg) must produce isUnfamiliarLocation=false
        // so the rx template renders the NEW_DEVICE heading branch.
        assertEquals(false, input.firstValue.model["isUnfamiliarLocation"])
    }

    @Test
    fun `render error increments email_render_error counter with template + exception class tag`() {
        whenever(renderer.render(any())).thenThrow(IllegalStateException("template missing"))

        val ex = org.junit.jupiter.api.Assertions.assertThrows(IllegalStateException::class.java) {
            // Wrap to Executable shape — `service.sendWelcome` returns
            // DeliveryResult and Kotlin's lambda picks the wrong assertThrows
            // overload (Supplier) when the body has a non-Unit return.
            service.sendWelcome(
                to = "user@example.com",
                locale = Locale.forLanguageTag("en"),
                userDisplayName = "Alice",
                catalogUrl = "https://qleex.com/masters",
            )
            Unit
        }
        // PR-40 review LOW-3 — assert non-null first to surface a clean
        // assertion failure rather than an opaque NPE if ex.message is ever null.
        org.junit.jupiter.api.Assertions.assertNotNull(ex.message)
        assertTrue(ex.message!!.contains("template missing"))
        // ADR 0012 — counter now carries `engine` + `locale` tags too so engine-flag
        // dashboards can slice by template engine during the MJML → react-email migration
        // soak window. Default flag → engine=mjml. Locale `en` round-trips through
        // `Locale.forLanguageTag("en").toLanguageTag()` → "en" (no region promotion).
        assertEquals(
            1.0,
            meterRegistry.counter(
                "email.render.error",
                "template", "account-welcome",
                "reason", "IllegalStateException",
                "engine", "mjml",
                "locale", "en",
            ).count(),
        )
    }

    @Test
    fun `render error counter uses 2-letter locale tag (ru) without region promotion`() {
        // Defends the Prometheus tag dimension against Locale.forLanguageTag("ru-RU")
        // style locales drifting in via a future caller — the `locale` tag must
        // stay 2-letter so dashboards filtering on `locale="ru"` don't lose data
        // to a separate `locale="ru-RU"` bucket. Reviewer-flagged MEDIUM on commit
        // 1a3c4d3.
        whenever(renderer.render(any())).thenThrow(IllegalStateException("template missing"))

        org.junit.jupiter.api.Assertions.assertThrows(IllegalStateException::class.java) {
            service.sendWelcome(
                to = "user@example.com",
                locale = Locale.forLanguageTag("ru"),
                userDisplayName = "Алиса",
                catalogUrl = "https://qleex.com/masters",
            )
            Unit
        }
        assertEquals(
            1.0,
            meterRegistry.counter(
                "email.render.error",
                "template", "account-welcome",
                "reason", "IllegalStateException",
                "engine", "mjml",
                "locale", "ru",
            ).count(),
        )
    }

    @Test
    fun `sendGiftCardActivated does NOT inject a reasonForReceipt override (PR-32 LOW-2)`() {
        // The gift-card-recipient disclosure is auto-injected by
        // EmailTemplateRenderer via the GIFT_CARD_RECIPIENT
        // PurposeCategory mapping. The bespoke override previously here
        // (PR-12 review-fix MED-3, lifted in PR-32) was a duplication
        // trap — a future copy change to the i18n bundle would silently
        // drift from the override. Pinning the absence keeps the
        // single-source-of-truth invariant.
        service.sendGiftCardActivated(
            to = "recipient@example.com",
            locale = Locale.forLanguageTag("ru"),
            purchaserName = "Buyer",
            masterContextLine = "Master · Service",
            amountDisplay = "5000 ₽",
            code = "GIFT-1234",
            expiresAtDisplay = "31.12.2026",
            personalMessage = null,
            catalogUrl = "https://qleex.com",
        )

        val input = argumentCaptor<EmailTemplateRenderer.RenderInput>()
        verify(renderer).render(input.capture())
        assertEquals("gift-card-activated", input.firstValue.template)
        assertNull(
            input.firstValue.model["reasonForReceipt"],
            "gift-card-activated must NOT pre-inject reasonForReceipt — renderer auto-injects via GIFT_CARD_RECIPIENT category",
        )
    }

    @Test
    fun `email tags carry template name and deliveryId for Postbox correlation`() {
        service.sendWelcome(
            to = "user@example.com",
            locale = Locale.forLanguageTag("ru"),
            userDisplayName = "Alice",
            catalogUrl = "https://qleex.com/masters",
        )

        val out = argumentCaptor<OutgoingEmail>()
        verify(emailDeliveryService).send(out.capture(), any())
        assertEquals("account-welcome", out.firstValue.tags["template"])
        assertEquals(out.firstValue.deliveryId.toString(), out.firstValue.tags["deliveryId"])
        assertEquals("ACCOUNT_WELCOME", out.firstValue.tags["eventType"])
    }
}
