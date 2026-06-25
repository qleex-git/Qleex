package com.qleex.security

import com.github.tomakehurst.wiremock.WireMockServer
import com.github.tomakehurst.wiremock.client.WireMock.aResponse
import com.github.tomakehurst.wiremock.client.WireMock.post
import com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo
import com.github.tomakehurst.wiremock.core.WireMockConfiguration.wireMockConfig
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.mock
import org.mockito.kotlin.verify
import org.mockito.kotlin.verifyNoInteractions
import org.mockito.kotlin.whenever

class CaptchaServiceTest {

    private val turnstile = mock<TurnstileService>()
    private val yandex = mock<YandexSmartCaptchaService>()
    private val registry = SimpleMeterRegistry()

    private fun service(provider: CaptchaProvider) =
        CaptchaService(CaptchaProperties(provider), turnstile, yandex, registry)

    @Test
    fun `NONE returns true without delegating to any provider`() {
        assertTrue(service(CaptchaProvider.NONE).verify("tok", "1.2.3.4", "act"))
        verifyNoInteractions(turnstile, yandex)
    }

    @Test
    fun `YANDEX delegates to SmartCaptcha and returns its verdict`() {
        whenever(yandex.verify(any(), any(), any())).thenReturn(true)
        assertTrue(service(CaptchaProvider.YANDEX).verify("tok", "1.2.3.4", "act"))
        verify(yandex).verify("tok", "1.2.3.4", "act")
        verifyNoInteractions(turnstile)
    }

    @Test
    fun `TURNSTILE delegates to Turnstile and returns its verdict`() {
        whenever(turnstile.verify(any(), any(), any())).thenReturn(false)
        assertFalse(service(CaptchaProvider.TURNSTILE).verify("tok", null, "act"))
        verify(turnstile).verify("tok", null, "act")
        verifyNoInteractions(yandex)
    }
}

class YandexSmartCaptchaServiceTest {

    private lateinit var meterRegistry: SimpleMeterRegistry
    private lateinit var wireMock: WireMockServer

    @BeforeEach
    fun setUp() {
        meterRegistry = SimpleMeterRegistry()
        wireMock = WireMockServer(wireMockConfig().dynamicPort())
        wireMock.start()
    }

    @AfterEach
    fun tearDown() {
        wireMock.stop()
    }

    /**
     * Builds a service whose `/validate` URL points at the running WireMock stub
     * (default), or at [validateUrl] when a transport-failure case needs an
     * unreachable endpoint.
     */
    private fun service(validateUrl: String = "${wireMock.baseUrl()}/validate"): YandexSmartCaptchaService =
        YandexSmartCaptchaService(
            YandexSmartCaptchaProperties(serverKey = "ysc2_test", validateUrl = validateUrl),
            meterRegistry,
        )

    private fun stubValidate(status: Int, body: String) {
        wireMock.stubFor(
            post(urlEqualTo("/validate"))
                .willReturn(
                    aResponse()
                        .withStatus(status)
                        .withHeader("Content-Type", "application/json")
                        .withBody(body),
                ),
        )
    }

    private fun count(result: String): Double =
        meterRegistry.counter("captcha.verify", "provider", "yandex", "result", result).count()

    // ── mirrors the original blank-token contract ────────────────────────────────

    @Test
    fun `blank or null token is rejected without a network call`() {
        val svc = service()
        assertFalse(svc.verify(null, "1.2.3.4", "act"))
        assertFalse(svc.verify("", "1.2.3.4", "act"))
        assertFalse(svc.verify("   ", "1.2.3.4", "act"))
        assertEquals(3.0, count("missing_token"))
    }

    // ── verdict parsing ──────────────────────────────────────────────────────────

    @Test
    fun `status ok yields allowed=true`() {
        stubValidate(200, """{"status":"ok","message":"OK"}""")

        assertTrue(service().verify("good-token", "1.2.3.4", "act"))
        assertEquals(1.0, count("success"))
    }

    @Test
    fun `status failed yields false`() {
        // Bad / expired / replayed token — SmartCaptcha returns status=failed.
        stubValidate(200, """{"status":"failed","message":"invalid token"}""")

        assertFalse(service().verify("bad-token", "1.2.3.4", "act"))
        assertEquals(1.0, count("failed"))
        assertEquals(0.0, count("success"))
    }

    @Test
    fun `any non-ok status (including unexpected) is treated as failed`() {
        // The service only treats exactly status=="ok" as success; everything
        // else routes to the 'failed' bucket and fails closed.
        stubValidate(200, """{"status":"weird-future-value"}""")

        assertFalse(service().verify("tok", null, "act"))
        assertEquals(1.0, count("failed"))
    }

    // ── malformed / empty body ───────────────────────────────────────────────────

    @Test
    fun `empty body fails closed as error`() {
        // No JSON at all → RestClient body(...) returns null → transport-error bucket.
        stubValidate(200, "")

        assertFalse(service().verify("tok", "1.2.3.4", "act"))
        assertEquals(1.0, count("error"))
        assertEquals(0.0, count("success"))
    }

    @Test
    fun `malformed json fails closed as error`() {
        // Parse failure is caught by the broad catch → 'error' result + false.
        stubValidate(200, "{not-json")

        assertFalse(service().verify("tok", "1.2.3.4", "act"))
        assertEquals(1.0, count("error"))
    }

    @Test
    fun `5xx from SmartCaptcha fails closed as error`() {
        // RestClient's default status handler throws on 5xx → caught → fail-closed.
        stubValidate(503, """{"status":"ok"}""")

        assertFalse(service().verify("tok", "1.2.3.4", "act"))
        assertEquals(1.0, count("error"))
    }

    // ── transport exception → fail-closed ────────────────────────────────────────

    @Test
    fun `transport exception fails closed (unreachable endpoint)`() {
        // Port 1 is never listening → connection refused → 'error' + false.
        val svc = service(validateUrl = "http://localhost:1/validate")

        assertFalse(svc.verify("tok", "1.2.3.4", "act"))
        assertEquals(1.0, count("error"))
        assertEquals(0.0, count("success"))
    }
}
