package com.qleex.security

import com.github.tomakehurst.wiremock.WireMockServer
import com.github.tomakehurst.wiremock.client.WireMock.aResponse
import com.github.tomakehurst.wiremock.client.WireMock.post
import com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo
import com.github.tomakehurst.wiremock.core.WireMockConfiguration.wireMockConfig
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

class TurnstileServiceTest {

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

    private fun stubSiteverifyResponse(body: String) {
        wireMock.stubFor(
            post(urlEqualTo("/v0/siteverify"))
                .willReturn(
                    aResponse()
                        .withStatus(200)
                        .withHeader("Content-Type", "application/json")
                        .withBody(body),
                ),
        )
    }

    private fun service(
        enabled: Boolean,
        secretKey: String = "secret",
        verifyUrl: String = "http://localhost/verify",
        expectedHostnames: List<String> = emptyList(),
    ): TurnstileService {
        val props = TurnstileProperties(
            enabled = enabled,
            secretKey = secretKey,
            verifyUrl = verifyUrl,
            expectedHostnames = expectedHostnames,
        )
        return TurnstileService(props, meterRegistry)
    }

    private fun count(result: String): Double =
        meterRegistry.counter("turnstile.verify", "result", result).count()

    @Test
    fun `verify returns true when disabled and increments disabled metric`() {
        val service = service(enabled = false, secretKey = "")

        assertTrue(service.verify(null, null, TurnstileActions.PHONE_OTP_REQUEST))
        assertTrue(service.verify("some-token", "127.0.0.1", TurnstileActions.STAFF_LOGIN))

        assertEquals(2.0, count("disabled"))
    }

    @Test
    fun `verify returns false when enabled and token is null`() {
        val service = service(enabled = true)

        assertFalse(service.verify(null, "127.0.0.1", TurnstileActions.PHONE_OTP_REQUEST))

        assertEquals(1.0, count("missing_token"))
    }

    @Test
    fun `verify returns false when enabled and token is blank`() {
        val service = service(enabled = true)

        assertFalse(service.verify("", "127.0.0.1", TurnstileActions.PHONE_OTP_REQUEST))
        assertFalse(service.verify("  ", "127.0.0.1", TurnstileActions.PHONE_OTP_REQUEST))

        assertEquals(2.0, count("missing_token"))
    }

    @Test
    fun `verify returns false when enabled and API call fails`() {
        // Unreachable port → transport error → 'error' result + fail-closed.
        val service = service(enabled = true, verifyUrl = "http://localhost:1/nonexistent")

        assertFalse(service.verify("some-token", "127.0.0.1", TurnstileActions.PHONE_OTP_REQUEST))
        assertEquals(1.0, count("error"))
    }

    @Test
    fun `verify accepts when hostname and action match`() {
        stubSiteverifyResponse(
            """{"success":true,"hostname":"qleex.com","action":"phone_otp_request"}""",
        )
        val svc = service(
            enabled = true,
            verifyUrl = "${wireMock.baseUrl()}/v0/siteverify",
            expectedHostnames = listOf("qleex.com", "master.qleex.com"),
        )

        assertTrue(svc.verify("good-token", "1.2.3.4", TurnstileActions.PHONE_OTP_REQUEST))
        assertEquals(1.0, count("success"))
    }

    @Test
    fun `verify rejects token with hostname not in allow-list (VB3)`() {
        // Phishing relay: token issued for "evil.example.com" widget (attacker
        // copied our public site key), replayed to our backend. siteverify
        // returns success=true but the hostname betrays the relay.
        stubSiteverifyResponse(
            """{"success":true,"hostname":"evil.example.com","action":"phone_otp_request"}""",
        )
        val svc = service(
            enabled = true,
            verifyUrl = "${wireMock.baseUrl()}/v0/siteverify",
            expectedHostnames = listOf("qleex.com"),
        )

        assertFalse(svc.verify("relayed-token", "1.2.3.4", TurnstileActions.PHONE_OTP_REQUEST))
        assertEquals(1.0, count("hostname_mismatch"))
        assertEquals(0.0, count("success"))
    }

    @Test
    fun `empty expectedHostnames disables hostname enforcement`() {
        // Dev / staging legitimately may not configure hostnames — and an empty
        // list must not block traffic. Audit-2026-05-09 deliberate choice.
        stubSiteverifyResponse(
            """{"success":true,"hostname":"localhost","action":"phone_otp_request"}""",
        )
        val svc = service(
            enabled = true,
            verifyUrl = "${wireMock.baseUrl()}/v0/siteverify",
            expectedHostnames = emptyList(),
        )

        assertTrue(svc.verify("dev-token", "127.0.0.1", TurnstileActions.PHONE_OTP_REQUEST))
        assertEquals(1.0, count("success"))
    }

    @Test
    fun `verify rejects token with action different from expected (VB4)`() {
        // Cross-form replay: token minted for "phone_otp_request" widget but
        // submitted to staff_login endpoint. action field on the token reveals
        // the mismatch even though Cloudflare validates the token itself.
        stubSiteverifyResponse(
            """{"success":true,"hostname":"qleex.com","action":"phone_otp_request"}""",
        )
        val svc = service(
            enabled = true,
            verifyUrl = "${wireMock.baseUrl()}/v0/siteverify",
            expectedHostnames = listOf("qleex.com"),
        )

        // Caller claims this token was minted for staff_login; widget signed it as phone_otp_request.
        assertFalse(svc.verify("cross-form-token", "1.2.3.4", TurnstileActions.STAFF_LOGIN))
        assertEquals(1.0, count("action_mismatch"))
        assertEquals(0.0, count("success"))
    }

    @Test
    fun `verify rejects when Cloudflare returns success=false`() {
        stubSiteverifyResponse(
            """{"success":false,"error-codes":["invalid-input-response"]}""",
        )
        val svc = service(
            enabled = true,
            verifyUrl = "${wireMock.baseUrl()}/v0/siteverify",
        )

        assertFalse(svc.verify("bad-token", "1.2.3.4", TurnstileActions.PHONE_OTP_REQUEST))
        assertEquals(1.0, count("failed"))
    }
}
