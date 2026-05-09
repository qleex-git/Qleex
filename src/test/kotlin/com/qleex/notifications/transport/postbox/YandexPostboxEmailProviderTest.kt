package com.qleex.notifications.transport.postbox

import com.github.tomakehurst.wiremock.WireMockServer
import com.github.tomakehurst.wiremock.client.WireMock.aResponse
import com.github.tomakehurst.wiremock.client.WireMock.findAll
import com.github.tomakehurst.wiremock.client.WireMock.post
import com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor
import com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo
import com.github.tomakehurst.wiremock.core.WireMockConfiguration.wireMockConfig
import com.qleex.notifications.transport.ConfigurationSet
import com.qleex.notifications.transport.OutgoingEmail
import com.qleex.notifications.transport.SendStatus
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.util.Base64
import java.util.UUID

/**
 * WireMock-backed contract test for [YandexPostboxEmailProvider]. Exercises the SES v2
 * SDK call shape against a stubbed HTTP server so we catch:
 *  - Endpoint path the SDK actually hits (sanity-check for endpointOverride routing).
 *  - That all eight compliance headers ride through to the wire body via RawMessage.
 *  - Configuration-set name reaches Postbox (consent-gate enforcement at infrastructure).
 *  - Tags + From/To/ReplyTo land in the request as expected.
 *
 * The test does NOT prove Postbox itself accepts the call — that needs a sandbox YC identity
 * (Task #14). What it proves is "we are sending the bytes Postbox documents as expected".
 *
 * Audit verification for item D ("Postbox API runtime compatibility"): if the SDK call shape
 * here matches the AWS SES v2 reference and Postbox docs say they're SES v2 compatible, the
 * call should succeed against a real sandbox identity.
 */
class YandexPostboxEmailProviderTest {

    private lateinit var wireMock: WireMockServer
    private lateinit var provider: YandexPostboxEmailProvider

    @BeforeEach
    fun setUp() {
        wireMock = WireMockServer(wireMockConfig().dynamicPort())
        wireMock.start()

        val properties = PostboxProperties(
            endpoint = wireMock.baseUrl(),
            region = "ru-central1",
            accessKey = "test-access-key",
            secretKey = "test-secret-key",
            webhookSecret = "test-webhook-secret",
            defaultFromAddress = "noreply@qleex.com",
            defaultFromName = "Qleex",
            replyToAddress = "support@qleex.com",
        )
        provider = YandexPostboxEmailProvider(
            properties = properties,
            rawMessageBuilder = PostboxRawMessageBuilder(),
            meterRegistry = SimpleMeterRegistry(),
        )
    }

    @AfterEach
    fun tearDown() {
        wireMock.stop()
    }

    @Test
    fun `successful send hits the SES v2 outbound-emails path with raw message and config set`() {
        wireMock.stubFor(
            post(urlPathEqualTo("/v2/email/outbound-emails")).willReturn(
                aResponse()
                    .withStatus(200)
                    .withHeader("Content-Type", "application/json")
                    .withBody("""{"MessageId":"postbox-test-123"}"""),
            ),
        )

        val email = sampleEmail(template = "booking-confirmed", consentSet = ConfigurationSet.TRANSACTIONAL_TRACKED)
        val result = provider.send(email)

        assertEquals(SendStatus.SENT, result.status)
        assertEquals("postbox-test-123", result.providerMessageId)

        val requests = wireMock.findAll(postRequestedFor(urlPathEqualTo("/v2/email/outbound-emails")))
        assertEquals(1, requests.size, "should hit the SES v2 outbound-emails endpoint exactly once")

        val body = requests[0].bodyAsString
        // Configuration-set selection survived — privacy gate enforced at infrastructure.
        assertTrue(
            body.contains("\"ConfigurationSetName\":\"transactional-tracked\""),
            "ConfigurationSetName must reach Postbox: $body",
        )
        // EmailTags array rode through (SES v2 names this field `EmailTags`, not `Tags`).
        assertTrue(body.contains("\"EmailTags\""), "EmailTags missing: $body")
        assertTrue(body.contains("\"template\""), "template tag missing: $body")
        // RawMessage carries the canonical eight compliance headers — decode base64 + grep.
        val rawData = RAW_DATA_REGEX.find(body)?.groupValues?.get(1)
            ?: error("RawMessage Data field missing from request body: $body")
        val mime = String(Base64.getDecoder().decode(rawData), Charsets.UTF_8)
        // Eight compliance headers (the OutgoingEmail.requireCompleteHeaders contract).
        listOf(
            "List-Unsubscribe:",
            "List-Unsubscribe-Post:",
            "Auto-Submitted:",
            "X-Auto-Response-Suppress:",
            "Precedence:",
            "Message-ID:",
            "X-Qleex-Template:",
            "X-Qleex-Locale:",
        ).forEach { header ->
            assertTrue(mime.contains(header, ignoreCase = true), "$header missing from MIME: ${mime.lines().take(30).joinToString("\n")}")
        }
        // Deterministic Message-ID survived JavaMail.saveChanges() — checks that
        // PostboxRawMessageBuilder re-applies headers AFTER saveChanges (audit fix).
        assertTrue(
            mime.contains("Message-ID: <11111111-2222-3333-4444-555555555555@qleex.com>", ignoreCase = true),
            "Deterministic Message-ID was clobbered by JavaMail; saveChanges() guard regressed: $mime",
        )
    }

    @Test
    fun `MessageRejected with suppressed-list reason maps to REJECTED_SUPPRESSED PERMANENT`() {
        wireMock.stubFor(
            post(urlPathEqualTo("/v2/email/outbound-emails")).willReturn(
                aResponse()
                    .withStatus(400)
                    .withHeader("x-amzn-ErrorType", "MessageRejected")
                    .withHeader("Content-Type", "application/json")
                    .withBody("""{"message":"Email address is on the account-level suppressed list"}"""),
            ),
        )

        val result = provider.send(sampleEmail())
        assertEquals(SendStatus.REJECTED_SUPPRESSED, result.status)
        assertNotNull(result.errorMessage)
    }

    @Test
    fun `5xx server error maps to TRANSIENT for retry`() {
        wireMock.stubFor(
            post(urlPathEqualTo("/v2/email/outbound-emails")).willReturn(
                aResponse()
                    .withStatus(500)
                    .withHeader("x-amzn-ErrorType", "InternalServerError")
                    .withBody("""{"message":"Internal server error"}"""),
            ),
        )

        val result = provider.send(sampleEmail())
        assertEquals(SendStatus.TRANSIENT, result.status)
    }

    private fun sampleEmail(
        template: String = "otp-login",
        consentSet: ConfigurationSet = ConfigurationSet.TRANSACTIONAL_UNTRACKED,
    ): OutgoingEmail {
        val deliveryId = UUID.fromString("11111111-2222-3333-4444-555555555555")
        return OutgoingEmail(
            deliveryId = deliveryId,
            to = "test@example.com",
            from = "noreply@qleex.com",
            replyTo = "support@qleex.com",
            subject = "Test subject",
            htmlBody = "<html><body>Test</body></html>",
            plainBody = "Test",
            headers = mapOf(
                "List-Unsubscribe" to "<https://qleex.com/unsubscribe?token=abc>, <mailto:unsubscribe@qleex.com>",
                "List-Unsubscribe-Post" to "List-Unsubscribe=One-Click",
                "Auto-Submitted" to "auto-generated",
                "X-Auto-Response-Suppress" to "All",
                "Precedence" to "bulk",
                "Message-ID" to "<$deliveryId@qleex.com>",
                "X-Qleex-Template" to template,
                "X-Qleex-Locale" to "ru",
            ),
            tags = mapOf("template" to template, "locale" to "ru", "role" to "client"),
            configurationSet = consentSet,
        )
    }

    companion object {
        private val RAW_DATA_REGEX = Regex("\"Raw\":\\{\"Data\":\"([^\"]+)\"")
    }
}
