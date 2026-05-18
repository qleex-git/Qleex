package com.qleex.notifications.synthetic

import com.qleex.common.scheduling.JobConfig
import com.qleex.common.scheduling.ScheduledJobExecutor
import com.qleex.notifications.content.EmailContent
import com.qleex.notifications.content.EmailPreviewFixtures
import com.qleex.notifications.content.EmailTemplateRenderer
import com.qleex.notifications.delivery.DeliveryResult
import com.qleex.notifications.delivery.EmailDeliveryService
import com.qleex.notifications.transport.postbox.PostboxProperties
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.invocation.InvocationOnMock
import org.mockito.kotlin.any
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import java.util.UUID

/**
 * Behavioural contract for [EmailSyntheticTemplateMonitor]:
 *  - happy path: 34 templates × 2 locales = 68 sends + 68 `email.synthetic.sent`
 *    counter increments, single `email.synthetic.run.completed` increment.
 *  - render failure on one (template, locale): that pair's
 *    `email.synthetic.render.fail{template,locale,reason}` increments,
 *    iteration continues (the run does NOT abort).
 *  - send failure on one pair: `email.synthetic.send.fail{...}` increments,
 *    iteration continues.
 *  - blank recipient: skip + warn, no calls to renderer / delivery.
 *
 * The @Scheduled cron + ScheduledJobExecutor wrapping is exercised at the
 * integration level (CI boot test); here we mock the executor to invoke the
 * lambda inline, so per-probe behaviour can be observed directly.
 */
class EmailSyntheticTemplateMonitorTest {

    private val executor: ScheduledJobExecutor = mock()
    private val renderer: EmailTemplateRenderer = mock()
    private val deliveryService: EmailDeliveryService = mock()
    private val postboxProperties = PostboxProperties(
        defaultFromAddress = "noreply@qleex.com",
        defaultFromName = "Qleex",
        replyToAddress = "support@qleex.com",
    )
    private val meterRegistry = SimpleMeterRegistry()

    private fun build(recipient: String = "synthetic@qleex.com") = EmailSyntheticTemplateMonitor(
        executor = executor,
        renderer = renderer,
        deliveryService = deliveryService,
        postboxProperties = postboxProperties,
        syntheticProperties = EmailSyntheticProperties(
            enabled = true,
            recipient = recipient,
            paceMs = 0, // zero pace — tests must complete fast
        ),
        meterRegistry = meterRegistry,
    )

    @BeforeEach
    fun setUp() {
        // Mock executor invokes the work lambda inline so we can observe side effects.
        whenever(executor.execute(any<JobConfig>(), any<() -> Unit>())).thenAnswer { invocation: InvocationOnMock ->
            @Suppress("UNCHECKED_CAST")
            val action = invocation.getArgument<() -> Unit>(1)
            action()
            null
        }
    }

    private fun stubRenderSuccess() {
        whenever(renderer.render(any<EmailTemplateRenderer.RenderInput>())).thenAnswer {
            EmailContent(
                subject = "test subject",
                htmlBody = "<html></html>",
                plainBody = "test plain body",
                previewText = "preview snippet",
                headers = mapOf(
                    "List-Unsubscribe" to "<https://qleex.com/u/x>",
                    "List-Unsubscribe-Post" to "List-Unsubscribe=One-Click",
                    "Auto-Submitted" to "auto-generated",
                    "X-Auto-Response-Suppress" to "All",
                    "Precedence" to "bulk",
                    "Message-ID" to "<test@qleex.com>",
                    "X-Qleex-Template" to "test",
                    "X-Qleex-Locale" to "ru",
                ),
            )
        }
    }

    @Test
    fun `happy path — 34 templates × 2 locales = 68 sends + counter increments`() {
        stubRenderSuccess()
        whenever(deliveryService.send(any(), any())).thenReturn(DeliveryResult.Sent("msg-id"))

        build().run()

        val expectedTotalProbes = EmailPreviewFixtures.ALL_TEMPLATES.size * 2
        verify(deliveryService, times(expectedTotalProbes)).send(any(), any())

        // Sum across all template+locale tag combinations.
        val sentTotal = meterRegistry.find("email.synthetic.sent").counters()
            .sumOf { it.count() }
        assertEquals(expectedTotalProbes.toDouble(), sentTotal)

        // Per-template-pair tagging: each (template, locale) combo has its own series.
        assertEquals(
            expectedTotalProbes,
            meterRegistry.find("email.synthetic.sent").counters().size,
        )

        assertEquals(1.0, meterRegistry.counter("email.synthetic.run.completed").count())
    }

    @Test
    fun `render failure on one template — render-fail counter increments, run continues`() {
        // Render throws ONLY for otp-login + ru; succeeds for everything else.
        whenever(renderer.render(any<EmailTemplateRenderer.RenderInput>())).thenAnswer { invocation ->
            val input = invocation.getArgument<EmailTemplateRenderer.RenderInput>(0)
            if (input.template == "otp-login" && input.locale.toLanguageTag() == "ru") {
                throw IllegalStateException("template render bug")
            }
            EmailContent(
                subject = "x", htmlBody = "<html></html>", plainBody = "x",
                previewText = "preview",
                headers = stubHeaders(),
            )
        }
        whenever(deliveryService.send(any(), any())).thenReturn(DeliveryResult.Sent("msg-id"))

        build().run()

        assertEquals(
            1.0,
            meterRegistry.counter(
                "email.synthetic.render.fail",
                "template", "otp-login",
                "locale", "ru",
                "reason", "IllegalStateException",
            ).count(),
        )

        // Iteration continued: 67 of 68 sent (one render-failed pair didn't reach send).
        val sentTotal = meterRegistry.find("email.synthetic.sent").counters().sumOf { it.count() }
        assertEquals((EmailPreviewFixtures.ALL_TEMPLATES.size * 2 - 1).toDouble(), sentTotal)
    }

    @Test
    fun `send failure on one template — send-fail counter increments, run continues`() {
        stubRenderSuccess()
        // Mockito: throw on the very first call, succeed on all subsequent.
        whenever(deliveryService.send(any(), any()))
            .thenThrow(RuntimeException("Postbox 503"))
            .thenReturn(DeliveryResult.Sent("msg-id"))

        build().run()

        val sendFailTotal = meterRegistry.find("email.synthetic.send.fail").counters()
            .sumOf { it.count() }
        assertEquals(1.0, sendFailTotal)

        // Iteration continued: 67 of 68 sent.
        val sentTotal = meterRegistry.find("email.synthetic.sent").counters().sumOf { it.count() }
        assertEquals((EmailPreviewFixtures.ALL_TEMPLATES.size * 2 - 1).toDouble(), sentTotal)
    }

    @Test
    fun `blank recipient — skip + no renderer or delivery calls`() {
        build(recipient = "").run()

        verify(renderer, never()).render(any<EmailTemplateRenderer.RenderInput>())
        verify(deliveryService, never()).send(any(), any())
        assertEquals(0, meterRegistry.find("email.synthetic.sent").counters().size)
        // The "run.completed" counter does NOT fire on the blank-recipient path
        // — operator wants the absence of completed-runs to alert on the
        // "monitor configured but recipient blank" state too.
        assertEquals(0.0, meterRegistry.counter("email.synthetic.run.completed").count())
    }

    @Test
    fun `sent OutgoingEmail carries synthetic tag and UNTRACKED config set`() {
        stubRenderSuccess()
        whenever(deliveryService.send(any(), any())).thenReturn(DeliveryResult.Sent("msg-id"))

        build().run()

        val outgoingCaptor = argumentCaptor<com.qleex.notifications.transport.OutgoingEmail>()
        val eventTypeCaptor = argumentCaptor<String>()
        verify(deliveryService, times(EmailPreviewFixtures.ALL_TEMPLATES.size * 2))
            .send(outgoingCaptor.capture(), eventTypeCaptor.capture())

        // Every send must carry the synthetic-tag marker + UNTRACKED config set.
        outgoingCaptor.allValues.forEach { outgoing ->
            assertEquals("true", outgoing.tags["synthetic"])
            assertEquals(
                com.qleex.notifications.transport.ConfigurationSet.TRANSACTIONAL_UNTRACKED,
                outgoing.configurationSet,
            )
            assertEquals("synthetic@qleex.com", outgoing.to)
        }

        // EventType naming convention: SYNTHETIC_PROBE_<TEMPLATE_UPPERCASE_UNDERSCORE>
        // so PostboxWebhookEventDispatcher.recordSyntheticIfApplicable can derive
        // the template name back from the event type via the inverse transform.
        val firstEventType = eventTypeCaptor.firstValue
        assertTrue(
            firstEventType.startsWith("SYNTHETIC_PROBE_"),
            "Expected SYNTHETIC_PROBE_ prefix, got: $firstEventType",
        )
    }

    @Test
    fun `every template name round-trips through the SYNTHETIC_PROBE_ transform`() {
        // ADR 0012 §Phase 6.3 review-fix M2 — eventType extraction at webhook
        // time is the inverse of the send-side prefix-build. The transform is
        // not natively round-trippable for template names containing `.`,
        // digits-followed-by-underscore, or non-[a-z0-9-] characters; any
        // future template that breaks this contract would silently emit a
        // mis-shaped metric label at the webhook side (review caught the
        // theoretical risk; today all ALL_TEMPLATES match [a-z0-9-]).
        //
        // CI-gate: this test asserts the transform IS a round-trip for every
        // currently-known template name. A new template that fails this test
        // either (a) needs to be renamed to [a-z0-9-] only, or (b) requires
        // the eventType extraction logic in PostboxWebhookEventDispatcher to
        // be reworked.
        EmailPreviewFixtures.ALL_TEMPLATES.forEach { template ->
            val asEventType = "SYNTHETIC_PROBE_${template.uppercase().replace('-', '_')}"
            val extracted = asEventType
                .removePrefix("SYNTHETIC_PROBE_")
                .lowercase()
                .replace('_', '-')
            assertEquals(
                template, extracted,
                "Template name '$template' does not round-trip through the SYNTHETIC_PROBE_ " +
                    "transform. Got '$extracted'. Either rename the template to [a-z0-9-] only " +
                    "or rework PostboxWebhookEventDispatcher.recordSyntheticIfApplicable's extraction.",
            )
        }
    }

    private fun stubHeaders(): Map<String, String> = mapOf(
        "List-Unsubscribe" to "<https://qleex.com/u/x>",
        "List-Unsubscribe-Post" to "List-Unsubscribe=One-Click",
        "Auto-Submitted" to "auto-generated",
        "X-Auto-Response-Suppress" to "All",
        "Precedence" to "bulk",
        "Message-ID" to "<${UUID.randomUUID()}@qleex.com>",
        "X-Qleex-Template" to "test",
        "X-Qleex-Locale" to "ru",
    )
}
