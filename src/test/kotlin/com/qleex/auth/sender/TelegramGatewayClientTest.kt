package com.qleex.auth.sender

import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.kotlin.*
import org.springframework.http.HttpMethod
import org.springframework.http.MediaType
import org.springframework.test.web.client.MockRestServiceServer
import org.springframework.test.web.client.match.MockRestRequestMatchers.*
import org.springframework.test.web.client.response.MockRestResponseCreators.*
import org.springframework.web.client.RestClient

class TelegramGatewayClientTest {

    private lateinit var server: MockRestServiceServer
    private lateinit var client: TelegramGatewayClient
    private lateinit var meterRegistry: SimpleMeterRegistry

    @BeforeEach
    fun setUp() {
        meterRegistry = SimpleMeterRegistry()
        val props = SenderProperties(
            telegramGateway = SenderProperties.TelegramGatewayProps(
                enabled = true,
                token = "test-token",
                baseUrl = "https://gatewayapi.telegram.org",
                ttlSeconds = 300,
                callbackUrl = "",
            ),
        )

        val builder = RestClient.builder()
            .baseUrl("https://gatewayapi.telegram.org")
            .defaultHeader("Authorization", "Bearer test-token")
        server = MockRestServiceServer.bindTo(builder).build()

        // Use reflection to inject the RestClient built with mock server
        client = TelegramGatewayClient(props, meterRegistry)
        val field = TelegramGatewayClient::class.java.getDeclaredField("restClient")
        field.isAccessible = true
        field.set(client, builder.build())
    }

    @Test
    fun `send success parses requestId`() {
        server.expect(requestTo("https://gatewayapi.telegram.org/sendVerificationMessage"))
            .andExpect(method(HttpMethod.POST))
            .andRespond(withSuccess(
                """{"ok":true,"result":{"request_id":"req-123","phone_number":"+79991234567"}}""",
                MediaType.APPLICATION_JSON,
            ))

        val result = client.sendVerificationMessage("+79991234567", "123456")

        assertEquals("req-123", result.requestId)
        assertEquals(1.0, meterRegistry.counter("otp.delivery", "provider", "tg_gateway", "status", "sent").count())
        server.verify()
    }

    @Test
    fun `send fail with ok false throws SenderException`() {
        server.expect(requestTo("https://gatewayapi.telegram.org/sendVerificationMessage"))
            .andRespond(withSuccess(
                """{"ok":false,"error":"PHONE_NOT_FOUND"}""",
                MediaType.APPLICATION_JSON,
            ))

        val ex = assertThrows(SenderException::class.java) {
            client.sendVerificationMessage("+79991234567", "123456")
        }
        assertEquals("tg_gateway", ex.provider)
        assertTrue(ex.message!!.contains("PHONE_NOT_FOUND"))
        assertEquals(1.0, meterRegistry.counter("otp.delivery", "provider", "tg_gateway", "status", "failed").count())
    }

    @Test
    fun `send fail with HTTP error throws SenderException`() {
        server.expect(requestTo("https://gatewayapi.telegram.org/sendVerificationMessage"))
            .andRespond(withServerError())

        val ex = assertThrows(SenderException::class.java) {
            client.sendVerificationMessage("+79991234567", "123456")
        }
        assertEquals("tg_gateway", ex.provider)
        assertEquals(1.0, meterRegistry.counter("otp.delivery", "provider", "tg_gateway", "status", "failed").count())
    }

    @Test
    fun `checkDeliveryStatus success returns status string`() {
        server.expect(requestTo("https://gatewayapi.telegram.org/checkVerificationStatus"))
            .andRespond(withSuccess(
                """{"ok":true,"result":{"request_id":"req-123","delivery_status":{"status":"delivered"}}}""",
                MediaType.APPLICATION_JSON,
            ))

        val status = client.checkDeliveryStatus("req-123")

        assertEquals("delivered", status)
    }

    @Test
    fun `checkDeliveryStatus fail returns unknown`() {
        server.expect(requestTo("https://gatewayapi.telegram.org/checkVerificationStatus"))
            .andRespond(withServerError())

        val status = client.checkDeliveryStatus("req-123")

        assertEquals("unknown", status)
    }

    @Test
    fun `metrics increment on send`() {
        server.expect(requestTo("https://gatewayapi.telegram.org/sendVerificationMessage"))
            .andRespond(withSuccess(
                """{"ok":true,"result":{"request_id":"req-456"}}""",
                MediaType.APPLICATION_JSON,
            ))

        client.sendVerificationMessage("+79991234567", "654321")

        assertEquals(1.0, meterRegistry.counter("otp.delivery", "provider", "tg_gateway", "status", "sent").count())
        assertEquals(0.0, meterRegistry.counter("otp.delivery", "provider", "tg_gateway", "status", "failed").count())
    }

    // ─── Phase 6 audit-2026-05-09 — docs-verified additions ────────────────

    @Test
    fun `send strips formatting noise from phone before E164 send`() {
        server.expect(requestTo("https://gatewayapi.telegram.org/sendVerificationMessage"))
            .andExpect(jsonPath("$.phone_number").value("+79991234567"))
            .andRespond(withSuccess(
                """{"ok":true,"result":{"request_id":"req-789"}}""",
                MediaType.APPLICATION_JSON,
            ))

        // Operator pasted from CSV with stray formatting — must reach Gateway clean.
        client.sendVerificationMessage("+7 (999) 123-45-67", "111111")
        server.verify()
    }

    @Test
    fun `send forwards payload field for callback correlation`() {
        server.expect(requestTo("https://gatewayapi.telegram.org/sendVerificationMessage"))
            .andExpect(jsonPath("$.payload").value("otp-uuid-abc"))
            .andRespond(withSuccess(
                """{"ok":true,"result":{"request_id":"req-pl1","payload":"otp-uuid-abc"}}""",
                MediaType.APPLICATION_JSON,
            ))

        client.sendVerificationMessage("+79991234567", "222222", payload = "otp-uuid-abc")
        server.verify()
    }

    @Test
    fun `send omits payload when null`() {
        server.expect(requestTo("https://gatewayapi.telegram.org/sendVerificationMessage"))
            // Verify payload is absent: a present-but-null check via JsonPath
            // matches an explicit missing field.
            .andExpect(jsonPath("$.payload").doesNotExist())
            .andRespond(withSuccess(
                """{"ok":true,"result":{"request_id":"req-np1"}}""",
                MediaType.APPLICATION_JSON,
            ))

        client.sendVerificationMessage("+79991234567", "333333")
        server.verify()
    }

    @Test
    fun `send parses request_cost and remaining_balance`() {
        server.expect(requestTo("https://gatewayapi.telegram.org/sendVerificationMessage"))
            .andRespond(withSuccess(
                """{"ok":true,"result":{"request_id":"req-bal","request_cost":0.012,"remaining_balance":42.5}}""",
                MediaType.APPLICATION_JSON,
            ))

        val result = client.sendVerificationMessage("+79991234567", "444444")

        assertEquals(0.012, result.requestCost)
        assertEquals(42.5, result.remainingBalance)
        // Gauge reflects last-seen balance.
        val gauge = meterRegistry.find("tg_gateway.remaining_balance").gauge()
        assertNotNull(gauge)
        assertEquals(42.5, gauge!!.value())
    }

    @Test
    fun `revokeVerificationMessage success returns true and increments ok counter`() {
        server.expect(requestTo("https://gatewayapi.telegram.org/revokeVerificationMessage"))
            .andExpect(method(HttpMethod.POST))
            .andExpect(jsonPath("$.request_id").value("req-rv1"))
            .andRespond(withSuccess(
                """{"ok":true,"result":{"request_id":"req-rv1"}}""",
                MediaType.APPLICATION_JSON,
            ))

        assertTrue(client.revokeVerificationMessage("req-rv1"))
        assertEquals(1.0, meterRegistry.counter("tg_gateway.revoke", "result", "ok").count())
    }

    @Test
    fun `revokeVerificationMessage rejected when ok=false (already delivered)`() {
        // Per docs: "If the message has already been delivered or read, it will
        // not be removed." Telegram returns ok=false in that case.
        server.expect(requestTo("https://gatewayapi.telegram.org/revokeVerificationMessage"))
            .andRespond(withSuccess(
                """{"ok":false,"error":"MESSAGE_ALREADY_DELIVERED"}""",
                MediaType.APPLICATION_JSON,
            ))

        assertFalse(client.revokeVerificationMessage("req-rv2"))
        assertEquals(1.0, meterRegistry.counter("tg_gateway.revoke", "result", "rejected").count())
    }

    @Test
    fun `revokeVerificationMessage transport error swallowed and reported via error counter`() {
        server.expect(requestTo("https://gatewayapi.telegram.org/revokeVerificationMessage"))
            .andRespond(withServerError())

        // Best-effort: must not throw, fallback path already sent the SMS.
        assertFalse(client.revokeVerificationMessage("req-rv3"))
        assertEquals(1.0, meterRegistry.counter("tg_gateway.revoke", "result", "error").count())
    }

    @Test
    fun `checkDeliveryStatus failure increments unknown counter`() {
        server.expect(requestTo("https://gatewayapi.telegram.org/checkVerificationStatus"))
            .andRespond(withServerError())

        val status = client.checkDeliveryStatus("req-cd1")

        assertEquals("unknown", status)
        assertEquals(1.0, meterRegistry.counter("tg_gateway.status_check", "result", "unknown").count())
    }

    @Test
    fun `normalizeE164 strips noise but preserves leading plus`() {
        // Static helper, no HTTP — direct assertion as a safety net.
        val cases = listOf(
            "+7 (999) 123-45-67" to "+79991234567",
            "+79991234567" to "+79991234567",
            "+7\t999 1234567" to "+79991234567",
            "+1-555-0100" to "+15550100",
        )
        for ((raw, expected) in cases) {
            assertEquals(expected, TelegramGatewayClient.normalizeE164(raw), "input='$raw'")
        }
    }
}
