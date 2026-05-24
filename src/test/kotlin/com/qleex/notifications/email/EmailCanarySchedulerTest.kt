package com.qleex.notifications.email

import com.qleex.common.scheduling.JobConfig
import com.qleex.common.scheduling.ScheduledJobExecutor
import com.qleex.notifications.delivery.DeliveryResult
import com.qleex.notifications.transport.LifecycleEmailService
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.invocation.InvocationOnMock
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset

/**
 * Behavioural contract for [EmailCanaryScheduler]:
 *  - blank recipient → skip + warn (no metric increment, no send).
 *  - send success → email_canary_send{result=success} += 1.
 *  - send failure → email_canary_send{result=failure,errorClass} += 1, NO throw
 *    (scheduler must keep firing — one bad fire is not a permanent outage).
 *
 * The @Scheduled cron + ScheduledJobExecutor wrapping is integration-level; here
 * we exercise the inner `send()` via the executor lambda capture.
 */
class EmailCanarySchedulerTest {

    private val executor: ScheduledJobExecutor = mock()
    private val lifecycleEmail: LifecycleEmailService = mock()
    private val meterRegistry = SimpleMeterRegistry()
    private val clock: Clock = Clock.fixed(Instant.parse("2026-05-14T12:00:00Z"), ZoneOffset.UTC)

    private fun build(recipient: String = "canary@qleex.com") = EmailCanaryScheduler(
        executor = executor,
        lifecycleEmailService = lifecycleEmail,
        canaryProperties = EmailCanaryProperties(enabled = true, recipient = recipient),
        meterRegistry = meterRegistry,
        clock = clock,
    )

    @BeforeEach
    fun setUp() {
        // Capture the lambda the scheduler hands to executor.execute(JobConfig, action)
        // and run it inline so our assertions can observe the side-effects.
        whenever(executor.execute(any<JobConfig>(), any<() -> Unit>())).thenAnswer { invocation: InvocationOnMock ->
            @Suppress("UNCHECKED_CAST")
            val action = invocation.getArgument<() -> Unit>(1)
            action()
            null
        }
    }

    @Test
    fun `run with success — counter incremented, email sent`() {
        whenever(lifecycleEmail.sendEmailAddVerify(any(), any(), any(), anyOrNull()))
            .thenReturn(DeliveryResult.Sent(providerMessageId = "msg-1"))

        build().run()

        verify(lifecycleEmail).sendEmailAddVerify(eq("canary@qleex.com"), any(), any(), anyOrNull())
        // Success counter carries the same tag-set as failure (errorClass="" sentinel) so
        // Prometheus aggregations like `sum by (result) (rate(...[5m]))` don't drop bucket.
        assertEquals(
            1.0,
            meterRegistry.counter("email.canary.send", "result", "success", "errorClass", "").count(),
        )
    }

    @Test
    fun `run with send failure — failure counter incremented, no exception escapes`() {
        whenever(lifecycleEmail.sendEmailAddVerify(any(), any(), any(), anyOrNull()))
            .thenThrow(RuntimeException("Postbox 503"))

        // Scheduler must not throw — we want the next 15-min fire to still happen.
        build().run()

        assertEquals(
            1.0,
            meterRegistry.counter(
                "email.canary.send",
                "result", "failure",
                "errorClass", "RuntimeException",
            ).count(),
        )
        assertEquals(0.0, meterRegistry.counter("email.canary.send", "result", "success").count())
    }

    @Test
    fun `run with blank recipient — skip + no send + no counter`() {
        build(recipient = "").run()

        verify(lifecycleEmail, never()).sendEmailAddVerify(any(), any(), any(), anyOrNull())
        assertEquals(0.0, meterRegistry.counter("email.canary.send", "result", "success").count())
        assertEquals(0.0, meterRegistry.counter("email.canary.send", "result", "failure").count())
    }
}
