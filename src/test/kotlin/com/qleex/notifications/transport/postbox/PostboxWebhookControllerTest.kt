package com.qleex.notifications.transport.postbox

import tools.jackson.databind.json.JsonMapper
import com.qleex.notifications.transport.postbox.PostboxWebhookSignatureVerifier.VerifyResult
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.argThat
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.http.HttpStatus
import java.time.Instant

/**
 * Unit-level coverage of the controller's full request lifecycle: signature verification (delegated
 * to the verifier), body parsing, idempotency-vs-success-vs-dispatch-error fork, and the metric
 * tagging contract that ops dashboards rely on.
 *
 * The verifier itself has its own dedicated test (PostboxWebhookSignatureTest) — here we mock it
 * so each test can pin one branch of the controller's response matrix.
 */
class PostboxWebhookControllerTest {

    private val verifier: PostboxWebhookSignatureVerifier = mock()
    private val dedupRepo: NotificationEmailWebhookDedupRepository = mock()
    private val dispatcher: PostboxWebhookEventDispatcher = mock()
    private val objectMapper = JsonMapper.builder().build()
    private val meterRegistry = SimpleMeterRegistry()

    private lateinit var controller: PostboxWebhookController

    @BeforeEach
    fun setUp() {
        controller = PostboxWebhookController(verifier, dedupRepo, dispatcher, objectMapper, meterRegistry)
    }

    // ── Signature failures: every reject branch returns 401, no body, distinct metric tag ────

    @Test
    fun `missing signature header — 401, no dispatch, metric tag missing_header`() {
        whenever(verifier.verify(anyOrNull(), any())).thenReturn(VerifyResult.MissingHeader)

        val response = controller.handle(null, """{"providerMessageId":"x","eventType":"Bounce","occurredAt":"2026-05-09T12:00:00Z"}""".toByteArray())

        assertEquals(HttpStatus.UNAUTHORIZED, response.statusCode)
        verify(dispatcher, never()).dispatch(any(), any(), any(), any(), any(), any())
        assertMetric("missing_header")
    }

    @Test
    fun `malformed signature header — 401, distinct tag`() {
        whenever(verifier.verify(anyOrNull(), any())).thenReturn(VerifyResult.MalformedHeader)
        val response = controller.handle("garbage", "{}".toByteArray())
        assertEquals(HttpStatus.UNAUTHORIZED, response.statusCode)
        assertMetric("malformed_header")
    }

    @Test
    fun `expired replay window — 401, distinct tag`() {
        whenever(verifier.verify(anyOrNull(), any())).thenReturn(VerifyResult.ReplayWindowExceeded)
        val response = controller.handle("t=1,v1=abc", "{}".toByteArray())
        assertEquals(HttpStatus.UNAUTHORIZED, response.statusCode)
        assertMetric("replay_window")
    }

    @Test
    fun `signature mismatch — 401, distinct tag`() {
        whenever(verifier.verify(anyOrNull(), any())).thenReturn(VerifyResult.SignatureMismatch)
        val response = controller.handle("t=1,v1=abc", "{}".toByteArray())
        assertEquals(HttpStatus.UNAUTHORIZED, response.statusCode)
        assertMetric("signature_mismatch")
    }

    @Test
    fun `missing webhook secret in config — 401, distinct tag for ops alert`() {
        whenever(verifier.verify(anyOrNull(), any())).thenReturn(VerifyResult.MisconfiguredSecret)
        val response = controller.handle("t=1,v1=abc", "{}".toByteArray())
        assertEquals(HttpStatus.UNAUTHORIZED, response.statusCode)
        assertMetric("misconfigured_secret")
    }

    // ── Body parsing failures: 400, no dispatch ──────────────────────────────────────────────

    @Test
    fun `malformed JSON body — 400`() {
        whenever(verifier.verify(anyOrNull(), any())).thenReturn(VerifyResult.Valid(java.time.Instant.now()))
        val response = controller.handle("t=1,v1=abc", "{not json".toByteArray())
        assertEquals(HttpStatus.BAD_REQUEST, response.statusCode)
        verify(dispatcher, never()).dispatch(any(), any(), any(), any(), any(), any())
    }

    @Test
    fun `missing providerMessageId — 400`() {
        whenever(verifier.verify(anyOrNull(), any())).thenReturn(VerifyResult.Valid(java.time.Instant.now()))
        val response = controller.handle(
            "t=1,v1=abc",
            """{"eventType":"Bounce","occurredAt":"2026-05-09T12:00:00Z"}""".toByteArray(),
        )
        assertEquals(HttpStatus.BAD_REQUEST, response.statusCode)
        verify(dispatcher, never()).dispatch(any(), any(), any(), any(), any(), any())
    }

    @Test
    fun `bad occurredAt format — 400`() {
        whenever(verifier.verify(anyOrNull(), any())).thenReturn(VerifyResult.Valid(java.time.Instant.now()))
        val response = controller.handle(
            "t=1,v1=abc",
            """{"providerMessageId":"x","eventType":"Bounce","occurredAt":"not-a-timestamp"}""".toByteArray(),
        )
        assertEquals(HttpStatus.BAD_REQUEST, response.statusCode)
    }

    @Test
    fun `legacy messageId field accepted as providerMessageId fallback`() {
        // Documents the bridge backward-compat fallback noted in the controller header comment.
        whenever(verifier.verify(anyOrNull(), any())).thenReturn(VerifyResult.Valid(java.time.Instant.now()))
        val response = controller.handle(
            "t=1,v1=abc",
            """{"messageId":"<msg-1@qleex.com>","eventType":"Bounce","occurredAt":"2026-05-09T12:00:00Z"}""".toByteArray(),
        )
        assertEquals(HttpStatus.NO_CONTENT, response.statusCode)
        verify(dispatcher).dispatch(
            argThat { contains("<msg-1@qleex.com>") },
            argThat { this == "<msg-1@qleex.com>" },
            argThat { this == "Bounce" },
            any(), any(), any(),
        )
    }

    // ── Successful dispatch + idempotency contract (invariant 2 of the plan) ────────────────

    @Test
    fun `valid signature + first-time event — 204, dispatcher called once with correct eventKey`() {
        whenever(verifier.verify(anyOrNull(), any())).thenReturn(VerifyResult.Valid(java.time.Instant.now()))
        val occurredAt = Instant.parse("2026-05-09T12:00:00Z")

        val response = controller.handle(
            "t=1,v1=abc",
            """{"providerMessageId":"<msg-1@qleex.com>","eventType":"Delivery","occurredAt":"$occurredAt"}""".toByteArray(),
        )

        assertEquals(HttpStatus.NO_CONTENT, response.statusCode)
        val keyCaptor = argumentCaptor<String>()
        verify(dispatcher).dispatch(
            eventKey = keyCaptor.capture(),
            providerMessageId = any(),
            eventType = any(),
            occurredAt = any(),
            cleanupAfter = any(),
            body = any(),
        )
        assertEquals(
            "<msg-1@qleex.com>:Delivery:${occurredAt.toEpochMilli()}",
            keyCaptor.firstValue,
            "eventKey must be deterministic for replay deduplication",
        )
    }

    @Test
    fun `duplicate event — dispatch throws DataIntegrityViolationException, controller swallows to 204`() {
        // This is the heart of invariant 2: a duplicate Postbox replay must NOT mutate state and
        // must NOT surface as an error to the Cloud Function bridge (it would otherwise queue
        // exponentially-backed-off retries of an already-processed event).
        whenever(verifier.verify(anyOrNull(), any())).thenReturn(VerifyResult.Valid(java.time.Instant.now()))
        whenever(dispatcher.dispatch(any(), any(), any(), any(), any(), any()))
            .thenThrow(DataIntegrityViolationException("duplicate eventKey violates pkey"))

        val response = controller.handle(
            "t=1,v1=abc",
            """{"providerMessageId":"<msg-1@qleex.com>","eventType":"Open","occurredAt":"2026-05-09T12:00:00Z"}""".toByteArray(),
        )

        assertEquals(HttpStatus.NO_CONTENT, response.statusCode, "dup must look identical to fresh-success on the wire")
        // duplicate metric tag, NOT processed — proves the controller distinguishes for ops.
        assertEquals(1.0, meterRegistry.find("notification.email.webhook").tag("result", "duplicate").counter()?.count() ?: 0.0)
        assertEquals(0.0, meterRegistry.find("notification.email.webhook").tag("result", "processed").counter()?.count() ?: 0.0)
    }

    @Test
    fun `dispatcher throws unexpected exception — 500 so Cloud Function bridge requeues`() {
        // Anything other than a duplicate-key violation should bubble to a 500. The bridge
        // requeues; Postbox guarantees ≤7-day redelivery and the dedup table absorbs eventual
        // success.
        whenever(verifier.verify(anyOrNull(), any())).thenReturn(VerifyResult.Valid(java.time.Instant.now()))
        whenever(dispatcher.dispatch(any(), any(), any(), any(), any(), any()))
            .thenThrow(RuntimeException("downstream DB hiccup"))

        val response = controller.handle(
            "t=1,v1=abc",
            """{"providerMessageId":"<msg-2@qleex.com>","eventType":"Bounce","occurredAt":"2026-05-09T12:00:00Z"}""".toByteArray(),
        )

        assertEquals(HttpStatus.INTERNAL_SERVER_ERROR, response.statusCode)
    }

    private fun assertMetric(reasonTag: String) {
        val counter = meterRegistry.find("notification.email.webhook")
            .tag("result", "rejected")
            .tag("reason", reasonTag)
            .counter()
        assertEquals(1.0, counter?.count() ?: 0.0, "expected a single increment with reason=$reasonTag")
    }
}
